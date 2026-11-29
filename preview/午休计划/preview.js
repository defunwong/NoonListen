'use strict';
const $ = id => document.getElementById(id);
const BOOK_LENGTH = 9600;
const settingsKey = 'noon-editorial-prefs-v1';
const settingsForm = [
  {key:'wake', label:'起床时间', initial:'13:00'},
  {key:'delay', label:'闹钟延迟', initial:3, min:0, max:120, unit:'分钟'},
  {key:'share', label:'播放占剩余时间', initial:80, min:1, max:100, unit:'%'},
  {key:'limit', label:'单次最长播放', initial:25, min:1, max:180, unit:'分钟'},
  {key:'replay', label:'至少回听本次的比例', initial:40, min:0, max:100, unit:'%'},
  {key:'awake', label:'预计清醒时间上限', initial:10, min:0, max:120, unit:'分钟'},
  {key:'reconnect', label:'耳机重连时限', initial:3, min:1, max:60, unit:'分钟'}
];
const defaults = Object.fromEntries(settingsForm.map(f=>[f.key,f.initial]));
let prefs = {...defaults};
try {
  const saved=JSON.parse(localStorage.getItem(settingsKey));
  if(saved && settingsForm.every(f=>f.key==='wake'?/^([01]\d|2[0-3]):[0-5]\d$/.test(saved.wake):
    Number.isInteger(saved[f.key]) && saved[f.key]>=f.min && saved[f.key]<=f.max)) prefs={...saved};
} catch {}
const histories = [];
let now, lastPos, nextPos, session, alarm, page;
const clockSec = value => {const [h,m]=value.split(':').map(Number);return (h*60+m)*60};
const pad = value => String(value).padStart(2,'0');
function clock(seconds) {
  let minutes=Math.floor(seconds/60),d=Math.floor(minutes/1440);
  return (d>0?'次日 ':'')+pad(Math.floor(minutes/60)%24)+':'+pad(minutes%60);
}
function stamp(seconds) {
  let s=Math.max(0,Math.floor(seconds));
  return (s>=3600?Math.floor(s/3600)+':'+pad(Math.floor(s/60)%60):Math.floor(s/60))+':'+pad(s%60);
}
const starts=[0,520,1140,1700,2280,3400,4210,5100,6080,6980,8080,8830];
const names=['片段一','片段二','片段三','片段四','片段五','片段六','片段七','片段八','片段九','片段十','片段十一','片段十二'];
function chapter(position) {
  let index=0;for(let i=1;i<starts.length && starts[i]<=position;i++)index=i;
  return '第 '+(index+1)+' 集 · '+names[index];
}
function makePlan() {
  const ring=clockSec(prefs.wake)+prefs.delay*60;
  const minutes=Math.max(0,Math.min(prefs.limit,Math.floor((ring-now)*prefs.share/6000)));
  return {ring, minutes, stop:now+minutes*60, quiet:Math.max(0,Math.ceil((ring-now-minutes*60)/60)), started:now};
}
function reset() {
  now=clockSec($('clockPick').value);lastPos=3000;nextPos=2400;session=null;alarm=null;page='home';
  histories.length=0;
  histories.push({date:'11月28日',from:1800,to:3000,resume:2400,start:clockSec('12:35'),end:clockSec('12:55')});
  showPage('home');
}
function start(from=nextPos) {
  const plan=makePlan();if(plan.minutes<1||session)return;
  if(from>=BOOK_LENGTH)from=0;
  session={plan,from,pos:from,replay:prefs.replay,awake:prefs.awake,reconnect:prefs.reconnect,call:false,disconnected:false,expire:Infinity};
  alarm={state:'planned',at:plan.ring};showPage('home');
}
function finish(normal,failed=false) {
  if(!session)return;
  const s=session;lastPos=s.pos;
  nextPos=normal?Math.floor(s.from+Math.min((s.pos-s.from)*(100-s.replay)/100,s.awake*60)):lastPos;
  histories.unshift({date:'本次预览',from:s.from,to:lastPos,resume:nextPos,start:s.plan.started,end:now});
  alarm={state:failed?'failed':'scheduled',at:s.plan.ring};
  session=null;
}
function advance(seconds) {
  const until=now+seconds;
  if(session) {
    const s=session;
    const audible=!s.call && !s.disconnected;
    const bookEnd=audible?now+BOOK_LENGTH-s.pos:Infinity;
    const at=Math.min(until,s.plan.stop,s.expire,bookEnd);
    if(audible)s.pos=Math.min(BOOK_LENGTH,s.pos+at-now);
    now=at;
    if(now>=s.plan.stop || now>=s.expire || now>=bookEnd)finish(audible && now===s.plan.stop && s.pos<BOOK_LENGTH);
  }
  now=until;
  if(alarm?.state==='scheduled' && now>=alarm.at)alarm.state='ringing';
}
function setPalette(theme) {
  const palette = theme === 'wine' ? 'wine' : 'mist';
  document.documentElement.dataset.theme = palette;
  $('palette').value = palette;
  const cover = palette === 'wine' ? '../../app/src/main/res/drawable-nodpi/noon_folio.webp' : 'folio-mist.webp';
  if ($('folio').getAttribute('src') !== cover) $('folio').src = cover;
}
function setWidth(width) {
  $('device').dataset.width=width;
  document.querySelectorAll('[data-width][aria-pressed]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.width===width)));
}
function showPage(next) {
  page=next;$('home').hidden=page!=='home';$('top').hidden=page!=='home';$('history').hidden=page!=='history';
  if(next==='history')renderHistory();else render();
}
function renderHistory() {
  $('events').replaceChildren();
  for(const e of histories) {
    const row=document.createElement('article');row.className='entry';
    const date=document.createElement('time');date.textContent=e.date;
    const duration=document.createElement('h3');duration.textContent=clock(e.start)+' – '+clock(e.end);
    const startLine=document.createElement('p');startLine.textContent='起点　'+chapter(e.from)+'　'+stamp(e.from);
    const stopLine=document.createElement('p');stopLine.textContent='播到　'+chapter(e.to)+'　'+stamp(e.to);
    const nextLine=document.createElement('p');nextLine.textContent='建议续听　'+stamp(e.resume);
    const b=document.createElement('button');b.className='plain';b.textContent='从这次起点播放';b.disabled=!!session||makePlan().minutes<1;
    b.onclick=()=>start(e.from);row.append(date,duration,startLine,stopLine,nextLine,b);$('events').append(row);
  }
}
function render() {
  if(page==='history'){renderHistory();return}
  const p=session?.plan||makePlan();
  const past=!session && p.ring<=now,short=!past && p.minutes<1;
  const expected=clock(p.ring);
  const quiet=!session && alarm?.state==='scheduled' && alarm.at===p.ring && !past;
  $('planTitle').textContent=quiet?'安静休息':'本次午休';
  $('minutes').textContent=quiet?clock(alarm.at):String(p.minutes);
  $('durationLabel').textContent=quiet?'响铃':'分钟听书';
  document.querySelector('.metric').hidden=!quiet && (past||short);
  document.querySelector('.plan-body').hidden=quiet||past||short;
  $('heroMessage').hidden=!quiet&&!past&&!short;
  $('heroMessage').textContent=quiet?'系统已设置闹钟':past?'今天的响铃时间已过，请在午睡设置里选择新的起床时间。':short?'可播放时间不足 1 分钟，可单独设置 '+expected+' 的闹钟。':'';
  $('stopAt').textContent=clock(p.stop);$('ringAt').textContent=expected;
  $('alarmLabel').textContent='计划响铃';
  const quietSeconds=Math.max(0,p.ring-p.stop);
  $('quiet').textContent='停书后安静 '+(quietSeconds%60===0?(quietSeconds/60)+' 分钟':stamp(quietSeconds));
  const total=Math.max(1,p.ring-p.started);$('listeningLine').style.width=(p.minutes*6000/total)+'%';
  const underway=!!session,position=session?.pos??lastPos;
  $('position').textContent=stamp(position);$('lastLabel').textContent=underway?'当前播到':'上次播到';
  $('chapter').textContent=chapter(underway?position:nextPos);$('bookProgress').style.width=position/BOOK_LENGTH*100+'%';
  $('replaceBook').disabled=underway;$('play').disabled=!underway&&(past||short);
  $('playText').textContent=underway?'结束本次收听':nextPos>=BOOK_LENGTH?'从头收听':'从书内 '+stamp(nextPos)+' 续听';
  $('buttonSymbol').setAttribute('href',underway?'#stopIcon':'#playIcon');
  $('playState').hidden=!underway&&!(quiet&&p.minutes>0);
  if(quiet && p.minutes>0)$('playState').textContent='现在重新收听可播 '+p.minutes+' 分钟，'+clock(p.stop)+' 停书。';
  if(underway) {
    const s=session,remaining=Math.max(0,s.plan.stop-now);
    $('playState').textContent=s.call && s.disconnected?'通话中，耳机已断开':s.call?'通话中，已暂停':s.disconnected?
      '耳机已断开，等待重连 '+stamp(Math.max(0,s.expire-now)):'距停书 '+stamp(remaining);
  }
  const msg=[],state=alarm?.state;let action=null;
  if(past) {action=['调整起床时间',showSettings]}
  if(short && state!=='scheduled') {action=['只设 '+expected+' 闹钟',()=>{alarm={state:'scheduled',at:p.ring};render()}]}
  if(alarm && state!=='planned') {
    const at=clock(alarm.at);
    const notes={scheduled:at+' 闹钟已设',failed:at+' 闹钟设置失败',cancelled:at+' 本次闹钟已取消',ringing:at+' 闹钟正在响铃',dismissed:at+' 响铃已关闭'};
    if(notes[state]&&!quiet)msg.push(notes[state]);
    if(state==='failed' && now<alarm.at)action=['重试设置闹钟',()=>{alarm.state='scheduled';render()}];
    if(state==='ringing')action=['关闭响铃',()=>{alarm.state='dismissed';render()}];
  }
  $('notice').hidden=!msg.length&&!action&&!quiet;$('noticeText').hidden=!msg.length;$('noticeText').textContent=msg.join('　');
  $('noticeAction').hidden=!action;$('noticeAction').onclick=null;
  if(action){$('noticeAction').textContent=action[0];$('noticeAction').onclick=action[1]}
  $('alarmCancel').hidden=!['scheduled','failed'].includes(state);
}
function showSettings(){
  const area=$('inputs');area.replaceChildren();
  for(const f of settingsForm){
    const label=document.createElement('label');const text=document.createElement('span');text.textContent=f.label;
    const entry=document.createElement('span');entry.className='entryField';
    const input=document.createElement('input');input.name=f.key;input.required=true;input.type=f.key==='wake'?'time':'number';
    if(f.key!=='wake'){input.min=f.min;input.max=f.max;input.step=1;input.inputMode='numeric'}
    input.value=prefs[f.key];entry.append(input);
    if(f.unit){const u=document.createElement('span');u.className='unit';u.textContent=f.unit;entry.append(u)}
    label.append(text,entry);area.append(label);
  }
  $('prefs').showModal();
}
function control(kind) {
  if(!kind)return;
  if(kind==='reset'){prefs={...defaults};try{localStorage.removeItem(settingsKey)}catch{};$('clockPick').value='12:35';reset();return}
  if(kind==='oneMinute'){advance(60);render();return}
  if(kind==='start'){if(!session)start();return}
  if(['call','disconnected','finish','fail'].includes(kind) && !session && makePlan().minutes>0)start();
  if(!session) {
    if(kind==='fail' && makePlan().ring>now)alarm={state:'failed',at:makePlan().ring};
    render();return;
  }
  if(kind==='call')session.call=true;
  if(kind==='endCall')session.call=false;
  if(kind==='disconnected' && !session.disconnected){session.disconnected=true;session.expire=now+session.reconnect*60}
  if(kind==='connected'){session.disconnected=false;session.expire=Infinity}
  if(kind==='finish'||kind==='fail'){
    const at=session.plan.ring;
    advance(Math.max(0,session.plan.stop-now));
    if(kind==='fail')alarm={state:'failed',at};
  }
  render();
}
$('palette').onchange=e=>setPalette(e.target.value);
$('clockPick').onchange=reset;
$('example').onchange=e=>{const v=e.target.value;e.target.value='';control(v)};
$('historyButton').onclick=()=>showPage('history');$('back').onclick=()=>showPage('home');$('settingsButton').onclick=showSettings;
$('closePrefs').onclick=()=>$('prefs').close();$('replaceBook').onclick=()=>$('importInfo').showModal();$('closeImport').onclick=()=>$('importInfo').close();
$('prefsForm').onsubmit=e=>{e.preventDefault();const data=new FormData(e.target);
  for(const f of settingsForm)prefs[f.key]=f.key==='wake'?data.get(f.key):Number(data.get(f.key));
  try{localStorage.setItem(settingsKey,JSON.stringify(prefs))}catch{};$('prefs').close();render()};
$('play').onclick=()=>{if(session){finish(false);render()}else start()};
$('alarmCancel').onclick=()=>{if(alarm)alarm.state='cancelled';render()};
document.querySelectorAll('button[data-width]').forEach(b=>b.onclick=()=>setWidth(b.dataset.width));
const query=new URLSearchParams(location.search);
setPalette(query.get('theme'));
if(query.has('capture'))document.body.classList.add('capture');
setWidth(query.get('width')==='cover'?'cover':'open');reset();
let lastReal=Date.now();
setInterval(()=>{const actual=Date.now(),elapsed=Math.floor((actual-lastReal)/1000);if(!elapsed)return;lastReal+=elapsed*1000;if(session||alarm?.state==='scheduled'){advance(elapsed);render()}},500);
