(() => {
  'use strict';

  const films = {
    orbit: { title: '月背来信', en: 'LETTERS FROM THE FAR SIDE', genre: '科幻 / 冒险', year: 2026, length: '118 分钟', time: '14:20', blurb: '一封来自月球背面的旧电报，让独行的宇航员在最后一次日落前，重新听见了地球。', sizes: ['32.6 GB', '8.4 GB'] },
    city: { title: '雨巷追踪', en: 'AFTER THE RAIN', genre: '犯罪 / 悬疑', year: 2026, length: '106 分钟', time: '13:05', blurb: '雨季的最后一晚，一名失物招领员循着一卷胶片，走进霓虹深处一桩未解的失踪案。', sizes: ['27.2 GB', '6.8 GB'] },
    snow: { title: '白线以北', en: 'NORTH OF THE LINE', genre: '剧情 / 冒险', year: 2025, length: '124 分钟', time: '11:40', blurb: '暴雪封山前，疏远多年的兄妹沿着父亲留下的路标，重返地图上消失的边境哨所。', sizes: ['38.5 GB', '9.6 GB'] },
    coast: { title: '灯塔未眠', en: 'THE LAST BEACON', genre: '剧情 / 悬疑', year: 2025, length: '98 分钟', time: '09:15', blurb: '孤岛的灯塔即将熄灭。最后一位守塔人接起了海上来电，听筒里传来三十年前的声音。', sizes: ['24.8 GB', '5.5 GB'] }
  };
  const sites = { JYHUI: ['orbit', 'city', 'snow', 'coast'], BUGUTV: ['coast', 'snow', 'orbit', 'city'] };
  const updates = { JYHUI: ['14:20','13:05','11:40','09:15'], BUGUTV: ['15:10','13:45','12:30','09:50'] };
  const lastMovie = { JYHUI:'orbit', BUGUTV:'coast' };
  const drives = { quark: '夸克', xunlei: '迅雷' };
  const iconPaths = {
    arrow: '<path d="M5 12h13m-5-5 5 5-5 5"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
    enter: '<path d="M20 6v9H4m5-5-5 5 5 5"/>',
    plus: '<path d="M12 5v14M5 12h14"/>',
    cloud: '<path d="M7 17H6a4 4 0 0 1-.4-8 6.3 6.3 0 0 1 12-1A4.6 4.6 0 0 1 18 17h-1m-5-6v9m-3-3 3 3 3-3"/>',
    check: '<path d="m5 12 4.5 4.5L19 7"/>',
    clock: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7v5l3 2"/>',
    grid: '<rect x="3" y="3" width="7" height="7" rx="1.3"/><rect x="14" y="3" width="7" height="7" rx="1.3"/><rect x="3" y="14" width="7" height="7" rx="1.3"/><rect x="14" y="14" width="7" height="7" rx="1.3"/>',
    folder: '<path d="M3 7a2 2 0 0 1 2-2h5l2 3h7a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>',
    key: '<circle cx="8" cy="9" r="4"/><path d="m11 12 8 8 2-2-2-2 1-1-3-3"/>',
    refresh: '<path d="M20 7v5h-5"/><path d="M20 12a8 8 0 1 0-2 5M20 7l-2 2"/>',
    site: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c5 5 5 13 0 18-5-5-5-13 0-18Z"/>'
  };
  const icon = name => '<svg viewBox="0 0 24 24" class="icon" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">' + iconPaths[name] + '</svg>';
  const art = movie => '--art:url(art/' + movie + '.webp)';
  const screen = document.getElementById('screen');
  const overlay = document.getElementById('overlay');
  const demoButton = document.getElementById('demo');
  const caption = document.getElementById('demo-caption');
  const storageKey = 'luma.site-discovery.prototype.v1';
  const state = { page: 'discover', site: 'JYHUI', movie: 'orbit', dialog: '', provider: 'quark', logged: { JYHUI: true, BUGUTV: false }, tasks: [] };
  try {
    const history = JSON.parse(localStorage.getItem(storageKey) || '{}');
    state.logged.BUGUTV = history.bugLogged === true;
    if (Array.isArray(history.tasks)) state.tasks = history.tasks.filter(t => t && Object.hasOwn(films,t.movie) && Object.hasOwn(drives,t.provider) && Object.hasOwn(sites,t.site) && Number.isFinite(t.created));
  } catch (_) { /* Local demos also work with storage disabled. */ }
  let demoActive = false;
  let demoBefore;
  let timers = [];
  let returnTo = '[data-action="detail"]';
  let lastSignature = '';
  const demoOriginal = demoButton?.innerHTML;

  function persist() {
    if (!demoActive) {
      try { localStorage.setItem(storageKey, JSON.stringify({ bugLogged: state.logged.BUGUTV, tasks: state.tasks })); } catch (_) { /* Optional storage. */ }
    }
  }
  const stage = t => Date.now() - t.created >= 5200 ? 2 : Date.now() - t.created >= 2600 ? 1 : 0;
  const labels = ['已提交', '已存入网盘', '已收录到海报墙'];
  const findTask = (movie, provider) => state.tasks.find(t => t.movie === movie && t.provider === provider);
  const currentTask = () => findTask(state.movie, state.provider);
  const btn = (cls, action, content) => '<button class="' + cls + '" data-action="' + action + '">' + content + '</button>';
  function tabs() {
    return '<div class="site-tabs" aria-label="选择站点">' + Object.keys(sites).map(site =>
      '<button data-site="'+site+'" aria-pressed="'+(site===state.site)+'">'+site+'</button>').join('')+'</div>';
  }
  function card(movie, meta) {
    const f = films[movie];
    return '<button class="film-card'+(movie===state.movie?' current':'')+'" data-movie="'+movie+'" aria-label="查看'+f.title+'详情">'+
      '<span class="card-art" style="'+art(movie)+'"><span class="quality">4K</span><span class="card-time">'+f.length+'</span></span>'+
      '<span class="card-info"><strong>'+f.title+'</strong><small>'+(meta || f.genre+'　·　'+f.year)+'</small></span></button>';
  }
  function heroMarkup() {
    const f = films[state.movie], order = sites[state.site];
    return '<div class="hero-art"></div><div class="hero-copy"><div class="eyebrow"><i class="source-dot"></i>'+state.site+'　/　今日上新</div>'+
      '<h1>'+f.title+'</h1><div class="hero-en">'+f.en+'</div>'+
      '<div class="hero-meta"><span>'+f.year+'</span><span>'+f.genre+'</span><span>'+f.length+'</span><span class="format">4K HDR</span></div>'+
      '<p class="hero-summary">'+f.blurb+'</p><div class="hero-actions">'+btn('primary','detail','查看资源 '+icon('arrow'))+'</div></div>'+
      '<div class="hero-index"><span class="hero-count">'+String(order.indexOf(state.movie)+1).padStart(2,'0')+' / 04</span>'+
      order.map((m,i)=>'<button class="index-dot" data-pick="'+m+'" aria-pressed="'+(state.movie===m)+'" aria-label="精选影片 '+(i+1)+'，'+films[m].title+'"></button>').join('')+'</div>';
  }
  function siteTime(movie) {
    return updates[state.site][sites[state.site].indexOf(movie)];
  }
  function discover() {
    return '<section class="hero" style="'+art(state.movie)+'" aria-label="精选影片">'+heroMarkup()+'</section>'+
      '<section class="shelf"><div class="shelf-head"><div class="section-title"><div class="eyebrow">LATEST RELEASES</div><h2>最近更新</h2></div>'+
      '<div class="shelf-tools">'+tabs()+'<button class="refresh" data-action="refresh" aria-label="刷新最近更新" title="刷新最近更新">'+icon('refresh')+'</button></div></div><div class="film-grid">'+sites[state.site].map(m=>card(m,films[m].genre+'　·　'+siteTime(m)+' 更新')).join('')+'</div></section>';
  }
  function previewMovie(movie) {
    if (state.page!=='discover' || state.movie===movie || !films[movie]) return;
    state.movie=movie;
    lastMovie[state.site]=movie;
    const hero=screen.querySelector('.hero');
    hero.setAttribute('style', art(movie));
    hero.innerHTML=heroMarkup();
    screen.querySelectorAll('.film-card').forEach(el=>el.classList.toggle('current',el.dataset.movie===movie));
  }
  function collection() {
    const names = { library:['POSTER WALL','海报墙'], directory:['CLOUD DIRECTORY','网盘目录'], tasks:['TRANSFER HISTORY','转存记录'] };
    const name = names[state.page];
    const eligible = state.tasks.filter(t=>state.page==='tasks' || stage(t)>=(state.page==='library'?2:1));
    let body;
    if (!eligible.length) {
      const empty = state.page==='tasks'?'还没有转存记录':state.page==='library'?'还没有收录的影片':'网盘目录里还没有影片';
      body='<div class="empty-state">'+icon(state.page==='tasks'?'clock':state.page==='library'?'grid':'folder')+'<h3>'+empty+'</h3><p>从站点选一部影片，存入你的网盘。</p>'+btn('primary','browse','去站点找片 '+icon('arrow'))+'</div>';
    } else if (state.page==='library') {
      const movies=[...new Set(eligible.map(t=>t.movie))];
      body='<p class="collection-context">'+eligible.length+' 个已同步的网盘版本　·　按最近添加排序</p><div class="film-grid">'+movies.map(m=>card(m,eligible.filter(t=>t.movie===m).map(t=>drives[t.provider]+'网盘').join(' / ')+'　·　已入库')).join('')+'</div>';
    } else {
      body='<div class="task-list">'+eligible.map(t=>{
        const s=stage(t), detail=drives[t.provider]+'网盘 / '+films[t.movie].title+(state.page==='directory'?'.mkv':'');
        return '<button class="task-row" data-task="'+t.movie+':'+t.provider+'"><span class="task-art" style="'+art(t.movie)+'"></span><span class="task-copy"><strong>'+films[t.movie].title+'</strong><small>'+detail+'　·　'+(t.provider==='quark'?'2160p':'1080p')+'</small></span><span class="task-state">'+icon(s===0?'clock':'check')+' '+labels[s]+'</span>'+icon('arrow')+'</button>';
      }).join('')+'</div>';
    }
    return '<section class="collection"><div class="shelf-head"><div class="section-title"><div class="eyebrow">'+name[0]+'</div><h2>'+name[1]+'</h2></div></div>'+body+'</section>';
  }
  function renderPage() {
    document.body.dataset.page=state.page;
    document.querySelectorAll('[data-nav]').forEach(el=>{
      const active=el.dataset.nav===state.page;
      el.classList.toggle('active',active);
      if(active) el.setAttribute('aria-current','page'); else el.removeAttribute('aria-current');
    });
    screen.innerHTML=state.page==='discover'?discover():collection();
    lastSignature=signature();
  }
  function resourceRow(provider, i) {
    const t=findTask(state.movie,provider), drive=drives[provider];
    return '<div class="resource-row"><div class="resource-icon '+provider+'">'+icon('cloud')+'</div><div class="resource-meta"><strong>'+(i===0?'2160p · 4K HDR':'1080p · 全高清')+'</strong>'+
      '<small>'+drive+'分享　·　'+films[state.movie].sizes[i]+'</small></div>'+
      '<button data-save="'+provider+'" class="'+(i===0?'primary':'secondary')+'">'+(t?labels[stage(t)]:'存入'+drive)+' '+icon(t?'check':'plus')+'</button></div>';
  }
  function statusPanel() {
    const t=currentTask(), s=stage(t), drive=drives[t.provider];
    return '<div class="eyebrow">TRANSFER STATUS</div><h2>'+labels[s]+'</h2><p class="dialog-meta">'+films[t.movie].title+'　·　'+(t.provider==='quark'?'2160p · 4K HDR':'1080p · 全高清')+'</p>'+
      '<div class="status-panel"><div class="transfer-dest">'+icon('folder')+' '+drive+'网盘 / 根目录</div>'+
      '<ol class="steps">'+['提交转存','网盘写入','片库收录'].map((label,i)=>'<li class="'+(i<=s?'done':'pending')+'">'+icon(i<=s?'check':'clock')+label+'</li>').join('')+'</ol></div>'+
      '<div class="dialog-actions">'+(s===2?btn('primary','view-library','去海报墙 '+icon('arrow')):s===1?btn('primary','view-directory','查看网盘目录 '+icon('arrow')):btn('primary','view-tasks','查看转存记录 '+icon('arrow')))+btn('secondary','close','继续浏览')+'</div>';
  }
  function renderOverlay() {
    if (!state.dialog) {
      overlay.hidden=true;
      overlay.innerHTML='';
      document.body.classList.remove('dialog-open');
      return;
    }
    const login=state.dialog==='login', f=films[state.movie], compact=login;
    let inner;
    if(login) inner='<div class="eyebrow">BUGUTV</div><h2>连接站点账号</h2><p class="dialog-meta">最新片单与分享链接仅对已登录用户可见。</p><div class="status-panel">本次使用演示会话，无需输入账号或密码。</div><div class="dialog-actions">'+btn('primary','login','使用演示账号 '+icon('arrow'))+btn('secondary','close','取消')+'</div>';
    else if(state.dialog==='status') inner=statusPanel();
    else {
      const library=state.page==='library';
      const resources=library?state.tasks.filter(t=>t.movie===state.movie&&stage(t)>=2).map(t=>resourceRow(t.provider,t.provider==='quark'?0:1)).join(''):resourceRow('quark',0)+resourceRow('xunlei',1);
      inner='<div class="eyebrow">'+(library?'海报墙　/　已收录':state.site+'　/　影片资源')+'</div><h2>'+f.title+'</h2><p class="dialog-meta">'+f.year+'　·　'+f.genre+'　·　'+f.length+'</p><div class="resource-list">'+resources+'</div><div class="destination">'+icon('folder')+' 保存位置　对应网盘 / 根目录</div>';
    }
    overlay.hidden=false;
    document.body.classList.add('dialog-open');
    overlay.innerHTML='<div class="scrim" data-action="close"></div><section class="dialog'+(compact?' compact':'')+'" role="dialog" aria-modal="true" aria-label="'+(login?'登录站点':f.title)+'">'+btn('close','close',icon('close')+'<span class="sr-only">关闭</span>')+
      (compact?'':'<div class="dialog-art" style="'+art(state.movie)+'"></div>')+'<div class="dialog-body">'+inner+'</div></section>';
  }
  function focusSelector(selector, fallback) {
    const node=document.querySelector(selector)||document.querySelector(fallback||'button[data-nav="discover"]');
    if(node && !node.closest('[hidden]')) node.focus({preventScroll:true});
  }
  function openDialog(kind, source) {
    if(!state.dialog) returnTo=source || '[data-action="detail"]';
    state.dialog=kind;
    renderOverlay();
    focusSelector('#overlay [data-save="quark"],#overlay .dialog-actions .primary','#overlay .close');
  }
  function closeDialog(restore=true) {
    state.dialog='';
    renderOverlay();
    if(restore) focusSelector(returnTo,'[data-nav="discover"]');
  }
  function route(page) {
    if (!['discover','library','directory','tasks'].includes(page)) return;
    closeDialog(false);
    if(page==='discover') state.movie=lastMovie[state.site];
    state.page=page;
    renderPage();
    focusSelector('[data-nav="'+page+'"]');
  }
  function selectSite(site) {
    if(!Object.hasOwn(sites,site)) return;
    if(!state.logged[site]) { openDialog('login','[data-site="'+site+'"]'); return; }
    state.site=site;
    state.movie=lastMovie[site];
    state.page='discover';
    closeDialog(false);
    renderPage();
    focusSelector('[data-site="'+site+'"]');
  }
  function save(provider) {
    if (!Object.hasOwn(drives,provider)) return;
    state.provider=provider;
    if(!currentTask()) {
      state.tasks.unshift({movie:state.movie,site:state.site,provider,created:Date.now()});
      persist();
    }
    openDialog('status');
    lastSignature=signature();
  }
  function runAction(el) {
    if(el.dataset.nav) { route(el.dataset.nav); return; }
    if(el.dataset.site) { selectSite(el.dataset.site); return; }
    if(el.dataset.pick) { previewMovie(el.dataset.pick); focusSelector('[data-pick="'+el.dataset.pick+'"]'); return; }
    if(el.dataset.movie) {
      if(state.page==='discover') previewMovie(el.dataset.movie); else state.movie=el.dataset.movie;
      openDialog('detail','[data-movie="'+el.dataset.movie+'"]'); return;
    }
    if(el.dataset.task) {
      [state.movie,state.provider]=el.dataset.task.split(':');
      openDialog('status','[data-task="'+el.dataset.task+'"]'); return;
    }
    if(el.dataset.save) { save(el.dataset.save); return; }
    switch(el.dataset.action) {
      case 'detail': openDialog('detail'); break;
      case 'close': closeDialog(); break;
      case 'login': state.logged.BUGUTV=true; persist(); selectSite('BUGUTV'); break;
      case 'refresh': {
        renderPage();
        const refresh=screen.querySelector('[data-action="refresh"]');
        refresh.innerHTML=icon('check');
        refresh.setAttribute('aria-label','片单已刷新');
        refresh.title='片单已刷新';
        focusSelector('[data-action="refresh"]');
        setTimeout(()=>{ if(refresh.isConnected) {
          refresh.innerHTML=icon('refresh');
          refresh.setAttribute('aria-label','刷新最近更新'); refresh.title='刷新最近更新';
        } },1800);
        break;
      }
      case 'browse': route('discover'); break;
      case 'view-library': route('library'); focusSelector('[data-movie="'+state.movie+'"]','[data-nav="library"]'); break;
      case 'view-directory': route('directory'); break;
      case 'view-tasks': route('tasks'); break;
    }
  }
  function signature() { return state.tasks.map(t=>t.movie+t.provider+stage(t)).join('|'); }
  function activeSelector(el) {
    if(!el) return '';
    for(const key of ['action','save','movie','task','nav','site','pick']) if(el.dataset[key]) return '[data-'+key+'="'+el.dataset[key]+'"]';
    return '';
  }
  setInterval(()=>{
    const sig=signature();
    if(sig===lastSignature) return;
    lastSignature=sig;
    const active=activeSelector(document.activeElement);
    if(state.page!=='discover') renderPage();
    if(state.dialog==='status' || state.dialog==='detail') {
      renderOverlay();
      const target=active && overlay.querySelector(active);
      (target || overlay.querySelector('.dialog-actions .primary, [data-save]') || overlay.querySelector('.close'))?.focus({preventScroll:true});
    } else if(active && state.page!=='discover') focusSelector(active);
  },200);
  function setCaption(message) {
    if (caption) { caption.hidden=!message; caption.textContent=message; }
  }
  function startDemo() {
    if(demoActive) { stopDemo(); return; }
    demoBefore={tasks:state.tasks.slice(), logged:{...state.logged}};
    demoActive=true;
    state.tasks=[]; state.site='JYHUI';state.movie='orbit';lastMovie.JYHUI='orbit';
    route('discover');
    if(demoButton) { demoButton.textContent='停止演示'; demoButton.setAttribute('aria-pressed','true'); }
    const chapter=(ms,fn)=>timers.push(setTimeout(fn,ms));
    setCaption('在电视上浏览站点最近更新的影片');
    chapter(2500,()=>focusSelector('[data-action="detail"]'));
    chapter(4700,()=>{ openDialog('detail'); setCaption('同一部电影，按版本和网盘选择资源'); });
    chapter(7700,()=>{ focusSelector('[data-save="quark"]'); setCaption('选择 2160p 版本，按确定存入夸克'); });
    chapter(9800,()=>{ save('quark'); setCaption('已提交转存，正在等待网盘回执'); });
    chapter(12800,()=>setCaption('网盘已确认写入，片库正在同步'));
    chapter(15400,()=>{ setCaption('已收录，可从海报墙找到刚存的影片'); focusSelector('[data-action="view-library"]'); });
    chapter(18300,()=>{ route('library'); focusSelector('[data-movie="orbit"]'); setCaption('转存完成，影片已出现在海报墙'); });
    chapter(22600,()=>{ stopDemo(true); });
  }
  function stopDemo(complete=false) {
    if(!demoActive) return;
    timers.forEach(clearTimeout);timers=[];
    const endDemoTask=state.tasks[0];
    state.tasks=demoBefore.tasks; state.logged=demoBefore.logged;
    if(complete && endDemoTask && !findTask(endDemoTask.movie,endDemoTask.provider)) state.tasks.unshift(endDemoTask);
    demoActive=false; persist();
    if(demoButton) { demoButton.innerHTML=demoOriginal; demoButton.removeAttribute('aria-pressed'); }
    setCaption('');
    closeDialog(false);
    if(!complete) { state.page='discover'; state.site='JYHUI'; state.movie='orbit'; }
    renderPage();
    focusSelector(complete?'[data-movie="orbit"]':'[data-action="detail"]');
  }
  window.lumaDemo={start:startDemo,stop:()=>stopDemo(),get active(){return demoActive;}};
  document.addEventListener('click',event=>{
    const el=event.target.closest('[data-action], [data-nav], [data-movie], [data-pick], [data-site], [data-save], [data-task], #demo');
    if(!el) return;
    if(el.id==='demo') { startDemo();return; }
    if(demoActive) { stopDemo(); return; }
    runAction(el);
  });
  screen.addEventListener('focusin',event=>{
    const el=event.target.closest('[data-movie]');
    if(el && !state.dialog) previewMovie(el.dataset.movie);
  });
  const visibleButtons=()=>Array.from((state.dialog?overlay:document).querySelectorAll('button:not([disabled])')).filter(b=>!b.closest('[hidden]') && b.getClientRects().length);
  document.addEventListener('keydown',e=>{
    if(e.altKey || e.ctrlKey || e.metaKey) return;
    if(e.key==='Escape'||e.key==='Backspace') {
      e.preventDefault();
      if(demoActive) stopDemo(); else if(state.dialog) closeDialog(); else if(state.page!=='discover') route('discover'); else focusSelector('[data-action="detail"]');
      return;
    }
    if(e.key==='Tab' && state.dialog) {
      const buttons=visibleButtons(), i=buttons.indexOf(document.activeElement);
      if((e.shiftKey && i<=0)||(!e.shiftKey&&i===buttons.length-1)) {
        e.preventDefault(); buttons[e.shiftKey?buttons.length-1:0]?.focus();
      }
      return;
    }
    if(!['ArrowUp','ArrowDown','ArrowLeft','ArrowRight'].includes(e.key)) return;
    e.preventDefault();
    if(demoActive) { stopDemo(); return; }
    const options=visibleButtons(), current=document.activeElement;
    if(!options.includes(current)) { (screen.querySelector('[data-action=detail]')||options[0])?.focus();return; }
    const horizontal=e.key==='ArrowLeft'||e.key==='ArrowRight';
    const sign=e.key==='ArrowLeft'||e.key==='ArrowUp'?-1:1;
    const r=current.getBoundingClientRect();
    const center=a=>[(a.left+a.right)/2,(a.top+a.bottom)/2];
    const [x,y]=center(r);
    const scored=options.filter(b=>b!==current).map(b=>{
      const rect=b.getBoundingClientRect(),[bx,by]=center(rect);
      const main=(horizontal?bx-x:by-y)*sign;
      const cross=Math.abs(horizontal?by-y:bx-x);
      const overlap=horizontal?(r.bottom>=rect.top && r.top<=rect.bottom):(r.right>=rect.left && r.left<=rect.right);
      return {b,main,score:main+cross*(overlap?0.7:3)};
    }).filter(o=>o.main>2).sort((a,b)=>a.score-b.score);
    scored[0]?.b.focus();
  });
  renderPage();
  renderOverlay();
})();
