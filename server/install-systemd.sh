#!/bin/sh
# Single fresh site on an existing Nginx + Certbot host. No changes to other sites.
set -eu
umask 077
die() { printf '%s\n' "$*" >&2; exit 1; }
[ "$#" -eq 4 ] || die 'Usage: sh install-systemd.sh prepare|https DOMAIN LOOPBACK_PORT ADMIN_SHA256'
action=$1
domain=$2
port=$3
digest=$4
case "$digest" in *[!a-f0-9]*) die 'Use the SHA256 digest, never the administrator key' ;; esac
[ "${#digest}" -eq 64 ] || die 'Invalid SHA256 digest'
cd "$(dirname "$0")"
case "$action" in prepare|https) ;; *) die 'Unknown operation' ;; esac
case "$domain" in *[!a-z0-9.-]*) die 'Invalid domain' ;; esac
printf '%s' "$domain" | grep -Eq '^([a-z0-9][a-z0-9-]*[.])+[a-z]{2,}$' || die 'Invalid domain'
case "$port" in ''|*[!0-9]*|0*) die 'Invalid port' ;; esac
[ "$port" -ge 1024 ] && [ "$port" -le 65535 ] || die 'Invalid port'
[ "$(id -u)" -eq 0 ] || die 'Requires system administration privileges'
for tool in nginx certbot systemctl curl ss; do command -v "$tool" >/dev/null || die "Missing $tool"; done
[ -x /usr/bin/node ] && /usr/bin/node -e 'if (+process.versions.node.split(".")[0]<22) process.exit(1)' || die 'Node.js 22 or newer is required'
systemctl is-active --quiet nginx || die 'Nginx is not running'
nginx -t -q
nginx -T 2>/dev/null | grep -Fq 'include /etc/nginx/conf.d/*.conf;' || die 'Nginx conf.d is not enabled'
app=/opt/lumacore-config
envfile=/etc/lumacore-config.env
unit=/etc/systemd/system/lumacore-config.service
site=/etc/nginx/conf.d/lumacore-config.conf
webroot=/var/lib/lumacore-acme
marker="# lumacore-config $domain $port"
test_backend() {
  curl -fsS --max-time 5 -H "Host: $domain" -H 'X-Forwarded-Proto: https' "http://127.0.0.1:$port/" | grep -q 'LUMACORE'
}
if [ "$action" = prepare ]; then
  for file in "$app" "$envfile" "$unit" "$site" "$webroot" /var/lib/lumacore-config /var/lib/private/lumacore-config; do
    if [ -e "$file" ] || [ -L "$file" ]; then die "Existing path: $file"; fi
  done
  if ss -lntH "sport = :$port" | grep -q .; then die 'Backend port in use'; fi
  if nginx -T 2>/dev/null | awk '/^[[:space:]]*server_name[[:space:]]/{print}' | tr -s '[:space:];' '\n' | grep -Fxq "$domain"; then
    die 'Nginx already serves this hostname'
  fi
  for file in server.mjs public/index.html public/app.js public/style.css; do
    [ -f "$file" ] && [ ! -L "$file" ] || die "Missing regular file $file"
  done
  /usr/bin/node --check server.mjs
  /usr/bin/node --check public/app.js
  install -d -m 0755 "$app" "$app/public" "$webroot"
  install -m 0644 server.mjs "$app/"
  install -m 0644 public/index.html public/app.js public/style.css "$app/public/"
  (
    set -C
    {
      printf 'LUMA_ORIGIN=https://%s/\nLUMA_PORT=%s\nLUMA_ADMIN_SHA256=%s\n' "$domain" "$port" "$digest"
      printf 'LUMA_DATA=/var/lib/lumacore-config\nLUMA_BIND=127.0.0.1\n'
      /usr/bin/node -e 'console.log("LUMA_KEY="+require("node:crypto").randomBytes(32).toString("base64url"))'
    } > "$envfile"
    cat > "$unit" <<'UNIT'
[Unit]
Description=LumaCore family configuration
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/lumacore-config
DynamicUser=yes
StateDirectory=lumacore-config
StateDirectoryMode=0700
EnvironmentFile=/etc/lumacore-config.env
ExecStart=/usr/bin/node /opt/lumacore-config/server.mjs
UMask=0077
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
PrivateTmp=true
PrivateDevices=true
ProtectSystem=strict
ProtectHome=true
ProtectKernelTunables=true
ProtectControlGroups=true
RestrictSUIDSGID=true
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
CapabilityBoundingSet=
LimitCORE=0

[Install]
WantedBy=multi-user.target
UNIT
  )
  chmod 0644 "$unit"
  systemctl daemon-reload
  systemctl enable --now lumacore-config.service
  for delay in 1 2 3; do sleep "$delay"; if test_backend; then break; fi; done
  test_backend || die 'Local service check failed'
  (
    set -C
    cat > "$site" <<CONF
$marker
server {
    listen 80;
    listen [::]:80;
    server_name $domain;
    location ^~ /.well-known/acme-challenge/ { root $webroot; }
    location / { return 404; }
}
CONF
  )
  chmod 0644 "$site"
  if ! nginx -t -q; then mv "$site" "$site.disabled"; die 'Nginx validation failed'; fi
  systemctl reload nginx
  echo 'backend-ready'
  exit 0
fi

[ "$(head -1 "$site")" = "$marker" ] || die 'Site ownership check failed'
grep -Fxq "LUMA_ADMIN_SHA256=$digest" "$envfile" || die 'Wrong installation'
grep -Fxq "LUMA_ORIGIN=https://$domain/" "$envfile" || die 'Wrong hostname'
grep -Fxq "LUMA_PORT=$port" "$envfile" || die 'Wrong backend'
test_backend || die 'Backend unavailable'
[ ! -e "$site.pre-tls" ] || die 'TLS setup already attempted'
certbot certonly --non-interactive --webroot -w "$webroot" -d "$domain" --cert-name "$domain" \
  --keep-until-expiring --deploy-hook 'nginx -t -q && systemctl reload nginx'
certdir=/etc/letsencrypt/live/$domain
[ -s "$certdir/fullchain.pem" ] && [ -s "$certdir/privkey.pem" ] || die 'Certificate not found'
temp=$(mktemp "$site.XXXXXXXX")
cat > "$temp" <<CONF
$marker
server {
    listen 80;
    listen [::]:80;
    server_name $domain;
    location ^~ /.well-known/acme-challenge/ { root $webroot; }
    location / { return 308 https://$domain\$request_uri; }
}
server {
    listen 443 ssl;
    listen [::]:443 ssl;
    server_name $domain;
    ssl_certificate $certdir/fullchain.pem;
    ssl_certificate_key $certdir/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    location / {
        access_log off;
        client_max_body_size 32k;
        proxy_set_header Host \$http_host;
        proxy_set_header X-Forwarded-Proto \$scheme;
        proxy_set_header X-Real-IP \$remote_addr;
        proxy_set_header X-Forwarded-For \$remote_addr;
        proxy_pass http://127.0.0.1:$port/;
        proxy_cache off;
        proxy_buffering off;
        proxy_request_buffering off;
    }
}
CONF
chmod 0644 "$temp"
cp -p "$site" "$site.pre-tls"
mv "$temp" "$site"
if ! nginx -t -q || ! systemctl reload nginx; then
  mv "$site.pre-tls" "$site"
  die 'TLS configuration rejected, restored staged site'
fi
sleep 1
curl -fsS --resolve "$domain:443:127.0.0.1" "https://$domain/" | grep -q LUMACORE || die 'HTTPS check failed'
echo 'https-ready'
