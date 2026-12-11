# Windows-only fixture. Uses a temporary DPAPI vault and a local executable that impersonates ADB.
$ErrorActionPreference = 'Stop'
$scriptFile = Join-Path (Split-Path $PSScriptRoot) 'tools\Restore-PosterProviders.ps1'
$fixture = Join-Path ([IO.Path]::GetTempPath()) ('luma-provider-fixture-' + [Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($fixture)
$originalLocal = $env:LOCALAPPDATA
$originalTestDir = $env:LUMA_FIXTURE_DIR
try {
    $env:LOCALAPPDATA = $fixture
    $env:LUMA_FIXTURE_DIR = $fixture
    $src = Join-Path $fixture 'FixtureAdb.cs'
    $fake = Join-Path $fixture 'fixture-adb.exe'
    @'
using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
class FixtureAdb {
    static int Main(string[] args) {
        if (!args.Take(6).SequenceEqual(new[]{"-H","127.0.0.1","-P","5041","-s","fixture-tv"})) return 1;
        if (args.Any(a => a.Contains("synthetic-"))) return 1;
        string dir = Environment.GetEnvironmentVariable("LUMA_FIXTURE_DIR");
        string cmd = string.Join(" ",args.Skip(6));
        string stage = Path.Combine(dir,"byte-count"), ack = Path.Combine(dir,"receipt");
        string wake = Path.Combine(dir,"wake"), previous = Path.Combine(dir,"last-request");
        if (cmd == "get-state") Console.Write("device");
        else if (cmd.EndsWith(" id -u")) Console.Write("10123");
        else if (cmd.EndsWith(" mkdir -p files")) {}
        else if (args.Skip(6).Take(6).SequenceEqual(new[]{"shell","-T","run-as","dev.luma.tv","sh","-c"})
                && args.Length == 13 && Regex.IsMatch(args[12],@"^'umask 077; cat > files/\.poster-providers-[0-9a-f]{32}\.part'$")) {
            var data = new MemoryStream();
            Console.OpenStandardInput().CopyTo(data);
            string json = new UTF8Encoding(false,true).GetString(data.ToArray());
            if (json[0]!='{' || !json.EndsWith("}") || !json.Contains("synthetic-tmdb")
                || !json.Contains("synthetic-project") || !json.Contains("synthetic-client") || !json.Contains("synthetic-omdb")) return 1;
            File.WriteAllText(stage,data.Length.ToString());
        }
        else if (cmd.Contains(" stat -c %s ")) Console.Write(File.Exists(Path.Combine(dir,"truncate")) ? "1" : File.ReadAllText(stage));
        else if (cmd.EndsWith(" rm -f files/poster-providers-import.result")) File.Delete(ack);
        else if (cmd.Contains(" mv files/.poster-providers-") && cmd.EndsWith(" files/poster-providers-import.json")) {
            if (!File.Exists(stage) || File.Exists(Path.Combine(dir,"truncate"))) return 1;
            File.Delete(stage);
        }
        else if (cmd=="shell input keyevent KEYCODE_WAKEUP") File.WriteAllText(wake,"awake");
        else if (Regex.IsMatch(cmd,@"^shell am start --activity-single-top -a dev\.luma\.tv\.RESTORE_POSTER_PROVIDERS -d luma-restore://request/[0-9a-f]{32} -n dev\.luma\.tv/\.MainActivity$")) {
            if (!File.Exists(wake) || (File.Exists(previous) && File.ReadAllText(previous)==cmd)) return 1;
            File.Delete(wake);
            File.WriteAllText(previous,cmd);
            File.WriteAllText(ack,"ok");
        }
        else if (cmd.EndsWith(" cat files/poster-providers-import.result")) Console.Write(File.ReadAllText(ack));
        else if (cmd.EndsWith(" sh -c 'test ! -e files/poster-providers-import.json'")) {}
        else if (cmd.Contains(" rm -f files/.poster-providers-")) File.Delete(stage);
        else return 1;
        return 0;
    }
}
'@ | Set-Content -Encoding ASCII -LiteralPath $src
    $compiler = Join-Path $env:SystemRoot 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
    & $compiler /nologo /target:exe "/out:$fake" $src
    if ($LASTEXITCODE) { throw 'Fixture ADB compilation failed.' }
    $saveArgs = @('-NoProfile','-ExecutionPolicy','RemoteSigned','-File',$scriptFile,'-SaveFromStdin','-SaveOnly')
    $first = '{"tmdbToken":"synthetic-tmdb$&|<>;''\\\"","fanartKey":"synthetic-project"}'
    $second = '{"tmdbToken":"","fanartClientKey":"synthetic-client","omdbKey":"synthetic-omdb"}'
    foreach ($inputJson in @($first,$second)) {
        $report = $inputJson | powershell.exe @saveArgs 2>&1
        if ($LASTEXITCODE -or ($report -join '') -match 'synthetic-') { throw 'Private save or merge failed.' }
    }
    $vault = Join-Path $fixture 'LumaCore\poster-providers.dpapi'
    $before = [IO.File]::ReadAllBytes($vault)
    if ([Text.Encoding]::UTF8.GetString($before).Contains('synthetic-')) { throw 'Found plaintext in fixture vault.' }
    $ErrorActionPreference = 'Continue'
    $failed = '{"tmdbToken":"synthetic-malformed"' | powershell.exe @saveArgs 2>&1
    $invalidExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if (!$invalidExit -or ($failed -join '') -match 'synthetic-malformed' -or
            [Convert]::ToBase64String($before) -cne [Convert]::ToBase64String([IO.File]::ReadAllBytes($vault))) {
        throw 'Malformed input altered the vault or exposed its contents.'
    }
    $restoreArgs = @('-NoProfile','-ExecutionPolicy','RemoteSigned','-File',$scriptFile,
        '-Device','fixture-tv','-AdbServerPort','5041','-AdbPath',$fake)
    for ($restore = 0; $restore -lt 2; $restore++) {
        $report = powershell.exe @restoreArgs 2>&1
        if ($LASTEXITCODE -or ($report -join '') -notmatch 'confirmed' -or ($report -join '') -match 'synthetic-') {
            throw 'Private restore, wakeup, repeated delivery or receipt check failed.'
        }
    }
    [IO.File]::WriteAllText((Join-Path $fixture 'truncate'),'1')
    $ErrorActionPreference = 'Continue'
    $report = powershell.exe @restoreArgs 2>&1
    $invalidExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if (!$invalidExit -or ($report -join '') -notmatch 'private import transfer was incomplete' -or
            ($report -join '') -match 'synthetic-' -or [IO.File]::Exists((Join-Path $fixture 'byte-count'))) {
        throw 'Incomplete private transfer was published, left behind, or exposed.'
    }
    Write-Output 'PASS DPAPI save/merge, quoted shell stdin, size mismatch cleanup and repeated private restore with receipt'
} finally {
    $env:LOCALAPPDATA = $originalLocal
    $env:LUMA_FIXTURE_DIR = $originalTestDir
    $tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
    $verified = [IO.Path]::GetFullPath($fixture)
    if ((Split-Path $verified -Leaf) -match '^luma-provider-fixture-[a-f0-9]{32}$' -and
            [IO.Path]::GetDirectoryName($verified).TrimEnd('\') -eq $tempRoot.TrimEnd('\')) {
        Remove-Item -LiteralPath $verified -Recurse -Force
    }
}
