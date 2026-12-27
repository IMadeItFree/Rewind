'use strict';
const $=s=>document.querySelector(s), page=$('#page'), nav=$('#nav'), overlay=$('#overlay');
const esc=s=>String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const button=(action,body,cls='',name='')=>`<button data-act="${esc(action)}" class="${cls}"${name?' aria-label="'+esc(name)+'"':''}>${body}</button>`;
const icon=(a,k,n,c='')=>button(a,ic(k,23),'icon '+c,n);
const row=(a,k,t,d='')=>button(a,`<span class="badge">${ic(k)}</span><span class="grow"><b>${esc(t)}</b>${d?'<small>'+esc(d)+'</small>':''}</span>${ic('next',18)}`,'item');
const count=n=>n.toLocaleString()+(n===1?' memory':' memories');
const bytes=n=>n<1048576?Math.ceil(n/1024)+' KB':n<1073741824?(n/1048576).toFixed(1)+' MB':(n/1073741824).toFixed(1)+' GB';
const date=(t,day=true)=>t?new Date(t).toLocaleDateString('en-US',{timeZone:'UTC',year:'numeric',month:'long',...(day?{day:'numeric'}:{})}):'Undated';
const day=t=>t?new Date(t).toISOString().slice(0,10):'';
const video=x=>x.mime.startsWith('video/');
const tip=(k,title,message)=>`<div class="tip mt">${ic(k,20)}<div><b>${esc(title)}</b><p>${esc(message)}</p></div></div>`;
const tabs=[['photos','Timeline'],['albums','Albums'],['film','Recaps'],['lock','Private']];
let s,tab=0,filters={},detail=null,pos=0,items=[],more=false,scroll=0,modal='',timer,token=0;
function query(op,p={}){
  const r=JSON.parse(Rewind.query(op,JSON.stringify(p)));
  if(r.error)throw Error(r.error);
  return r;
}
function send(op,p={}){ Rewind.act(op,JSON.stringify(p)); }
function toast(t){const el=$('#toast');clearTimeout(timer);el.innerText=t;el.classList.add('show');timer=setTimeout(()=>el.classList.remove('show'),3100);}
function closeSheet(){modal='';overlay.hidden=true;overlay.replaceChildren();document.body.classList.remove('modal');}
function sheet(title,html,type='sheet'){
  modal=type;overlay.hidden=false;document.body.classList.add('modal');
  overlay.innerHTML=`<section class="sheet" role="dialog" aria-modal="true" aria-label="${esc(title)}">${type==='busy'?'':icon('close','x','Close')}<h2>${esc(title)}</h2>${html}</section>`;
}
function busy(text,cancel=false){
  sheet('',`<div class="center"><div class="spinner"></div><h2 id="progress" style="padding:0">${esc(text)}</h2><p>Keep Rewind open while it works.</p>${cancel?button('cancel','Stop','link mt'):''}</div>`,'busy');
}
function error(t){sheet('Something went wrong',`<p>${esc(t)}</p>${button('close','Got it','btn mt')}`)}
function imageTag(id,{priv=false,big=false,bg=false,lazy=false}={}){
  return `<img alt="" src="/${priv?'v':''}${big?'p':'t'}/${id}?${token}" class="${bg?'bg':''}" ${lazy?'loading="lazy"':''}>`;
}
function welcome(){
  return `<section class="welcome">${logo}${art}<div><h1>Your memories,<br><span class="serif">back in time.</span></h1><p>Bring your photos and videos together in one timeline, right on your phone.</p></div><footer>${button('import','Import memories '+ic('arrow'),'btn')}${button('guide','How to get my Snapchat export','link')}</footer></section>`;
}
function importer(){
  sheet('Import memories',`<p>Choose a Snapchat export or add photos and videos from your phone.</p>
    <div class="card mt">${row('files','zip','Choose files','ZIP, JSON, photos or videos')}${row('folder','folder','Choose a folder','Include all its subfolders')}</div>
    ${tip('info','Keep your originals','Rewind copies files onto this phone. Uninstalling it removes those copies. A list of download links alone has no photos or videos.')}
    <div class="center gap">${button('guide','How to get my Snapchat export '+ic('next',16),'link')}</div>`);
}
function guide(){
  const steps=[['Request your Memories','In Snapchat settings, open My Data. Choose a Memories export with the date range you want. Include JSON if offered.'],['Download the actual files','When the export is ready, download it. If it only has links, open its Memories page and download the photos and videos too.'],['Import into Rewind','Select the ZIP or extracted folder. Add memories_history.json and the downloaded files together or separately. Keep original filenames for date matching.']];
  sheet('Get your Memories',`<div class="steps room">${steps.map(([t,d])=>`<div class="step"><div><b>${t}</b><p>${d}</p></div></div>`).join('')}</div>${tip('clock','Dates in Rewind','Dates are matched from history, embedded metadata or filenames and shown in UTC. Edit missing or incorrect dates on any memory.')}${button('import','Choose an import '+ic('arrow'),'btn mt')}`);
}
function report(r){
  const ok=r.added||r.updated||r.duplicates;
  const title=r.added?'Memories imported':r.updated?'Dates updated':r.duplicates?'Already in Rewind':r.records?'History imported':'No media added';
  const m=r.records&&!r.added&&!r.duplicates&&!r.updated?tip('download','Photos and videos still needed','History contains dates and links. Download your actual media from Snapchat, then import those files too.'):r.added?tip('photos','Saved on this phone','Check your timeline and keep the original files backed up. Your gallery may sync saved copies and recaps.'):!ok?tip('info','Looking for your photos?','Rewind needs media files. A list of links alone cannot restore them.'):'';
  sheet(title,`<div class="row mt">${[[r.added,'Added'],[r.duplicates,'Duplicates'],[r.updated,'Dates fixed']].map(([n,d])=>`<div class="stat"><b>${n}</b><small>${d}</small></div>`).join('')}</div>${r.stopped?'<p>Import stopped. Completed copies were kept.</p>':''}${m}${r.skipped?`<p>Import notes · ${esc(r.reasons.join(' '))}</p>`:''}${button(s.total?'close':'import',s.total?'View timeline '+ic('arrow'):'Choose files again','btn mt')}`);
}
function hero(){
  if(!s.today)return '';
  const x=query('get',{id:s.today}),y=new Date().getFullYear()-new Date(x.t).getUTCFullYear();
  return button(s.todayCount>1?'filter:today':'open:'+x.id,`${imageTag(x.id,{big:true,bg:true})}<span class="tag">${ic('clock',16)} On this day</span><span class="herocap"><span><span class="serif">${y} year${y===1?'':'s'} ago</span><small>${date(x.t)}${s.todayCount>1?' · '+count(s.todayCount):''}</small></span><span class="icon white">${ic('arrow',24)}</span></span>`,'hero');
}
function timeline(){
  const f=filters.filter||'';
  const choices=[['','All'],['photo','Photos'],['video','Videos'],['star','Favorites'],['undated','Undated']];
  if(s.today)choices.push(['today','On this day']);
  return `<header class="top between">${logo}<div class="row">${icon('search','search','Search')}${icon('import','add','Import memories','ink')}</div></header>
    ${!filters.q&&!filters.album&&!filters.year&&!f?hero():''}
    <div class="group"><h2>Timeline</h2>${button('years',(filters.year||'All years')+' '+ic('down',15),'chip')}</div>
    ${filters.album||filters.q?button('clear',esc(filters.album||'“'+filters.q+'”')+ic('x',15),'chip on')+'<div class="gap"></div>':''}
    <div class="strip">${choices.map(([k,t])=>button('filter:'+k,(k==='star'?ic('star',15)+' ':'')+t,'chip'+(f===k?' on':''))).join('')}</div>
    <div id="results"></div>`;
}
function loadPage(reset=true,pages=1){
  if(reset)items=[];
  do{
    const r=query('page',{...filters,priv:tab===3,offset:items.length});
    items.push(...r.items);more=r.more;
  }while(--pages>0&&more);
  const el=$('#results');
  if(!items.length){el.innerHTML=`<section class="empty">${ic(tab===3?'lock':'photos',34)}<h3 class="gap">${tab===3?'No private memories yet':s.total?'No matches':'Start your timeline'}</h3><p>${tab===3?'Open a memory and tap Private to move it here.':s.total?'Try a different year or filter.':'Add your first photos or videos.'}</p>${button(tab===3?'tab:0':s.total?'clear':'import',tab===3?'Go to timeline':s.total?'Show all memories':'Import memories','link gap')}</section>`;return;}
  const groups=new Map();
  for(const x of items){const key=date(x.t,false);if(!groups.has(key))groups.set(key,[]);groups.get(key).push(x);}
  el.innerHTML=[...groups].map(([k,group])=>`<div class="month row between"><span>${k}</span><small>${count(group.length)}${more&&group.includes(items[items.length-1])?' shown':''}</small></div><div class="grid">${group.map(x=>button('open:'+x.id,imageTag(x.id,{priv:x.priv,lazy:true})+(video(x)?ic('play',16):'')+(x.star?ic('star',16).replace('<svg','<svg class="fav"'):''),'tile',x.name+', '+date(x.t))).join('')}</div>`).join('')+(more?button('more','Load more '+ic('down',17),'btn soft mt'):'');
}
function albums(){
  const smart=[['star','Favorites',s.stars,'star'],['video','Videos',s.videos,'play'],['photo','Photos',s.total-s.videos,'photos'],['undated','Undated',s.undated,'clock']];
  const card=(a,name,n,id,k)=>button(a,`<div class="alb">${imageTag(id,{bg:true,lazy:true})}${k?'<span class="badge">'+ic(k,18)+'</span>':''}</div><b>${esc(name)}</b><small>${count(n)}</small>`);
  return `<header class="top between"><h1>Albums</h1>${icon('import','add','Import memories','ink')}</header><div class="albumgrid gap">${smart.filter(c=>c[2]).map(([f,t,n,k])=>card('albumfilter:'+f,t,n,query('page',{filter:f}).items[0].id,k)).join('')}</div><div class="group"><h2>My albums</h2>${icon('helpalbum','add','How to create an album')}</div>${s.albums.length?'<div class="albumgrid">'+s.albums.map((a,i)=>card('album:'+i,a.name,a.count,a.cover)).join('')+'</div>':tip('albums','Give your favorites a home','Open a memory, tap Edit and add an album name.')}<section class="card room">${row('about','info','About this archive',count(s.total)+' on the timeline · '+bytes(s.size))}</section>`;
}
function stories(){
  return `<header class="top"><h1>Recaps</h1></header><div class="panel"><span class="label">${ic('shine',17)} Year in review</span><h2 class="serif mt">Your year in motion.</h2><p>Turn up to 12 highlights into a vertical video, ready to share.</p></div><div class="group"><h2>Choose a year</h2></div><div class="col">${s.years.map(y=>button('story:'+y.year,`${imageTag(y.cover,{bg:true,lazy:true,big:true})}<span class="herocap"><span><span class="serif">${y.year}</span><small>${count(y.count)}</small></span><span class="icon amber">${ic('film',22)}</span></span>`,'poster')).join('')||tip('year','No dated memories yet','Add a date to a memory to create your first recap.')}</div>`;
}
function vault(){
  if(s.unlocked)return `<header class="top between"><h1>Private</h1>${button('lock',ic('lock',17)+' Lock','chip on')}</header><div id="results"></div>`;
  return `<header class="top"><h1>Private</h1></header><div class="center"><div class="lockart">${ic('lock',68)}<span>✳</span></div><h2 class="room">Your private album</h2><p>${s.configured?'Enter your password to see your private photos and videos.':'Protect selected photos and videos with a password only you know.'}</p>${button('unlock',ic('lock',19)+(s.configured?' Unlock album':' Set up private album'),'btn room')}</div>${tip('info','How it works','Media files in this album are encrypted. File names, dates and notes stay in the local database. Copies outside Rewind are unchanged.')}`;
}
function render(y=0){
  s=query('summary');
  const empty=!s.total&&!s.configured;
  if(empty)tab=0;
  const pages=y?Math.ceil(items.length/60):1;
  detail=null;items=[];nav.hidden=empty;page.className=empty?'wide':'';
  page.innerHTML=empty?welcome():[timeline,albums,stories,vault][tab]();
  nav.innerHTML=empty?'':'<div class="tabs">'+tabs.map(([k,t],i)=>button('tab:'+i,'<span>'+ic(k,22)+'</span>'+t,i===tab?'active':'')).join('')+'</div>';
  if($('#results'))loadPage(true,pages);
  const active=$('.strip .on');if(active)active.parentNode.scrollLeft=Math.max(0,active.offsetLeft-92);
  window.scrollTo(0,y);
}
function openItem(id){
  if(!detail)scroll=window.scrollY;
  const x=query('get',{id});detail=x;pos=items.findIndex(i=>i.id===id);
  const tool=(a,k,t,c='')=>button(a,'<span class="badge">'+ic(k,21)+'</span>'+t,c);
  nav.hidden=true;page.className='wide';
  page.innerHTML=`<div class="detail"><div class="top">${icon('back','back','Back')}<div class="grow"><h2>${date(x.t)}</h2><small>${x.priv?'Private album':esc(x.album)||(video(x)?'Video':'Photo')}</small></div>${icon('options','more','More options')}</div>
    ${button(video(x)?'play':'zoom',imageTag(id,{big:true,priv:x.priv})+(video(x)?'<span class="icon white">'+ic('play',32)+'</span>':''),'viewer',video(x)?'Play video':'Full screen')}
    <div class="actions">${tool('star','star',x.star?'Favorited':'Favorite',x.star?'loved':'')}${tool('edit','edit','Edit')}${tool('move',x.priv?'photos':'lock',x.priv?'Restore':'Private')}${x.priv?tool('info','info','Info'):tool('save','download','Save')}</div>
    ${x.note?'<p>'+esc(x.note)+'</p>':''}<div class="row between mt">${pos>0?icon('prev','back','Previous memory'):'<span></span>'}${button('info',ic('info',16)+' Details','link')}${pos>=0&&(pos+1<items.length||more)?icon('next','next','Next memory'):'<span></span>'}</div></div>`;
  window.scrollTo(0,0);
}
function act(raw){
  const [op,arg]=raw.split(':'),n=Number(arg),x=detail;
  if(modal==='busy'&&op!=='cancel')return;
  if(op==='cancel'){send('cancel');$('#progress').innerText='Stopping…';return;}
  if(op==='submit'){
    const d=$('#date').value;
    if(!$('#date').reportValidity())return;
    const p={id:x.id,note:$('#note').value};
    if(!x.priv)p.album=$('#album').value;
    if(day(x.t)!==d)p.t=d?Date.parse(d+'T12:00:00Z'):0;
    closeSheet();send('change',p);return;
  }
  if(op==='find'){const value=$('#term').value.trim();filters={q:value};closeSheet();render();return;}
  closeSheet();
  switch(op){
    case 'close':break;
    case 'back':goBack();break;
    case 'import':importer();break;
    case 'guide':guide();break;
    case 'files':case 'folder':case 'lock':case 'unlock':send(op);break;
    case 'search':
      sheet('Search memories',`<label>File name, album or note<input id="term" type="search" maxlength="100" placeholder="Try a place or a name" value="${esc(filters.q||'')}"></label>${button('find','Search','btn mt')}`);$('#term').focus();break;
    case 'years':
      sheet('Jump to a year',`<div class="col mt">${button('sort',ic('tune',18)+(filters.ascending?' Oldest first':' Newest first'),'chip on')}<div>${row('year:0','photos','All years',count(s.total))}${s.years.map(y=>row('year:'+y.year,'year',y.year,count(y.count))).join('')}${s.undated?row('albumfilter:undated','clock','Undated',count(s.undated)):''}</div></div>`);break;
    case 'sort':filters.ascending=!filters.ascending;render();break;
    case 'year':filters.year=n;if(['undated','today'].includes(filters.filter))delete filters.filter;render();break;
    case 'tab':if(tab===3&&n!==3&&s.unlocked)send('lock');filters={};tab=n;render();break;
    case 'clear':filters={};render();break;
    case 'filter':filters.filter=arg;if(arg==='undated'||arg==='today')delete filters.year;render();break;
    case 'more':loadPage(false);break;
    case 'open':openItem(n);break;
    case 'prev':if(pos>0)openItem(items[pos-1].id);break;
    case 'next':
      if(pos+1>=items.length&&more){const r=query('page',{...filters,priv:tab===3,offset:items.length});items.push(...r.items);more=r.more;}
      if(pos>=0&&pos+1<items.length)openItem(items[pos+1].id);break;
    case 'info':
      sheet('Memory details',`<p>${esc(x.name)}</p><div class="card mt">${esc(x.mime)} · ${bytes(x.size)}<p>${date(x.t)}<br>${['No date available','From the file name','Embedded date','Matched to export history','Edited in Rewind'][x.src]}</p></div>${button('edit','Edit details','btn mt')}`);break;
    case 'options':sheet('Memory options',`<div class="mt">${row('info','info','File details')}${row('remove','trash','Remove from Rewind')}</div>`);break;
    case 'star':send('change',{id:x.id,star:!x.star});break;
    case 'edit':
      sheet('Edit memory',`<label>Date in Rewind<input type="date" id="date" min="1970-01-01" max="9998-12-31" value="${day(x.t)}"></label>
      ${x.priv?'<p>Notes and dates are stored without password encryption.</p>':`<label>Album<input id="album" list="named" maxlength="60" placeholder="Enter a new or existing album" value="${esc(x.album)}"></label><datalist id="named">${s.albums.map(a=>'<option value="'+esc(a.name)+'"></option>').join('')}</datalist>`}
      <label>Note<textarea id="note" maxlength="500" rows="3" placeholder="What do you remember?">${esc(x.note)}</textarea></label>${button('submit','Save changes','btn mt')}`);break;
    case 'move':
      sheet(x.priv?'Restore to timeline?':'Move to Private?',`<p>${x.priv?'The file in Rewind will be decrypted and visible on the timeline.':'Rewind will encrypt its copy and remove it from any album. Your original files and saved recaps stay where they are. Dates, names and notes remain in the app database without encryption.'}</p>${button('protect',x.priv?'Restore memory':'Move to Private','btn mt')}`);break;
    case 'protect':send('protect',{id:x.id,target:!x.priv});break;
    case 'remove':
      sheet('Remove this memory?',`<p>This permanently deletes Rewind’s copy. Keep another copy before removing it. Original files outside Rewind stay untouched.</p>${button('delete','Remove from Rewind','btn red mt')}${button('close','Cancel','btn soft gap')}`);break;
    case 'delete':send('remove',{id:x.id});break;
    case 'play':case 'save':send(op,{id:x.id});break;
    case 'zoom':document.body.insertAdjacentHTML('beforeend',`<div class="zoom" data-act="unzoom">${imageTag(x.id,{big:true,priv:x.priv})}${icon('unzoom','x','Close photo','white')}</div>`);break;
    case 'unzoom':$('.zoom')?.remove();break;
    case 'albumfilter':tab=0;filters={filter:arg};render();break;
    case 'album':tab=0;filters={album:s.albums[n].name};render();break;
    case 'helpalbum':sheet('Create an album',`<p>Choose a photo or video, tap Edit and type an album name. Enter the same name on another memory to group them.</p>${button('tab:0','Choose a memory','btn mt')}`);break;
    case 'about':
      sheet('Your local archive',`<p>Rewind stores a separate copy on this device. There’s no account or cloud backup. Deleting app data or uninstalling removes your archive and private album.</p>${tip('lock','Keep a separate backup','Rewind cannot recover a lost password. Gallery copies and recaps are outside the private album and may sync through your gallery settings.')}<div class="mt">${row('guide','download','Snapchat export guide')}</div><small>Rewind · 1.0.0 beta 1 · Independent of Snap Inc.</small>`);break;
    case 'story':
      sheet('Your '+n+' recap',`<p>Rewind picks up to 12 dated memories from your timeline. Photos and stills from videos become a silent, vertical MP4.</p>${tip('film','Saved to Movies / Rewind','Anyone with gallery access can see this video. Private memories are excluded.')}${button('create:'+n,ic('film')+' Make video','btn mt')}`);break;
    case 'create':send('recap',{year:n});break;
  }
}
function goBack(){
  if(modal==='busy'){toast('Wait for this step to finish or tap Stop.');return;}
  if(modal){closeSheet();return;}
  if($('.zoom')){$('.zoom').remove();return;}
  if(detail){render(scroll);return;}
  if(tab!==0||Object.keys(filters).length){act('tab:0');return;}
  send('exit');
}
function receive(kind,data={}){
  try{
    if(kind==='progress'){if($('#progress'))$('#progress').innerText=data.text;return;}
    if(kind==='busy'){busy(data.text,data.cancel);return;}
    if(kind==='locked'){
      token++;$('.zoom')?.remove();
      if(tab===3||detail?.priv){closeSheet();items=[];filters={};render();}
      else if(s)s.unlocked=false;
      return;
    }
    closeSheet();
    switch(kind){
      case 'error':error(data.text);break;
      case 'report':tab=0;filters={};render();report(data);break;
      case 'changed':
        if(detail){s=query('summary');openItem(detail.id);}
        else render(window.scrollY);
        break;
      case 'unlocked':tab=3;token++;filters={};render();break;
      case 'refresh':token++;render(scroll);if(data.text)toast(data.text);break;
      case 'done':if(data.text)toast(data.text);break;
      case 'saved':sheet('Recap saved',`<p>${esc(data.text)}</p>${button('close','Done','btn mt')}`);break;
    }
  }catch(e){error(e.message);}
}
window.goBack=goBack; window.receive=receive;
document.addEventListener('click',e=>{
  try{if(e.target===overlay&&modal!=='busy'){closeSheet();return;}
    const b=e.target.closest('[data-act]');if(b)act(b.dataset.act);
  }catch(err){error(err.message);}
});
document.addEventListener('keydown',e=>{if(e.key==='Enter'&&e.target.id==='term')act('find');if(e.key==='Escape')goBack();});
document.addEventListener('error',e=>{
  if(e.target.tagName==='IMG'){e.target.hidden=true;if(e.target.parentNode?.classList.contains('viewer'))e.target.parentNode.insertAdjacentHTML('beforeend','<span style="color:white">Preview unavailable</span>');}
},true);
try{render()}catch(e){page.innerHTML='<div class="room">'+logo+tip('info','Cannot open this archive',e.message)+'</div>';}

