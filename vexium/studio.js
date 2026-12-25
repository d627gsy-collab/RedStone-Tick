const root=document.documentElement;
const swatches=[['Фиолетовый','#8442ed','#c1a0ff'],['Голубой','#1265b8','#74d6ff'],['Красный','#bc2543','#ff8090'],['Зелёный','#087553','#69f4ba']];
function color(n){
  const [,main,light]=swatches[n];
  root.style.setProperty('--tone',main);root.style.setProperty('--violet',light);
  $$('#swatches button').forEach((b,i)=>b.setAttribute('aria-pressed',i===n));
  try{localStorage.setItem('vex-color',n)}catch{}
}
swatches.forEach(([name,main],i)=>{
  let b=document.createElement('button');b.textContent=name;b.style.setProperty('--sample',main);
  b.onclick=()=>{color(i);$('#palette').close()};$('#swatches').append(b);
});
let initial=0;try{initial=Number(localStorage.getItem('vex-color'))}catch{}
color(swatches[initial]?initial:0);
$('#theme').onclick=()=>$('#palette').showModal();
const scenes=['night','day','evening'], names=['Ночь','День','Закат'];
let time=0;
function setTime(i){
  time=i;root.dataset.time=scenes[i];
  $('#clock').textContent=['☾ Ночь','☀ День','◒ Закат'][i];
  $('#clock').setAttribute('aria-label',names[i]+'. Сменить время суток');
}
$('#clock').onclick=()=>setTime((time+1)%3);
setTime(0);
$('#divider').oninput=e=>$('.compare').style.setProperty('--split',e.target.value+'%');
const viewer=$('#viewer'),stage=$('#stage');
let scene=0;
function view(i){
  scene=(i+3)%3;
  viewer.className='photo';stage.dataset.scene=scenes[scene];
  $('#viewer-title').textContent=names[scene];
  if(!viewer.open)viewer.showModal();
}
$$('.thumbs button').forEach(b=>b.onclick=()=>view(scenes.indexOf(b.dataset.scene)));
$('#prev').onclick=()=>view(scene-1);
$('#next').onclick=()=>view(scene+1);
$('#apply').onclick=()=>{setTime(scene);viewer.close();location.hash='home'};
$('#filepick').onchange=e=>{
  const link=$('#source a'), file=e.target.value;
  link.href=file;link.download=file;link.textContent=file.endsWith('.jar')?'Скачать Vexium 6.0.0':'Скачать '+file;
  $('#source [data-jar-status]').textContent='';
};
if(!reduced){
  const sceneLayer=$('.landscape');
  $('.hero').onpointermove=e=>{
    if(e.pointerType==='mouse')sceneLayer.style.translate=(.5-e.clientX/innerWidth)*14+'px '+(.5-e.offsetY/700)*7+'px';
  };
  $('.hero').onpointerleave=()=>sceneLayer.style.translate='';
  const reveal=new IntersectionObserver(entries=>entries.forEach(entry=>{
    if(entry.isIntersecting){
      entry.target.animate([{opacity:.25,transform:'translateY(18px)'},{opacity:1,transform:'none'}],{duration:540,easing:'ease-out'});
      reveal.unobserve(entry.target);
    }
  }));
  $$('.content').forEach(el=>reveal.observe(el));
  document.addEventListener('click',e=>{
    if(!e.target.closest('button,a')||!e.detail)return;
    const host=$('dialog[open]')||document.body;
    for(let i=0;i<8;i++){
      const part=document.createElement('i');part.className='pixel';
      part.style.left=e.clientX+'px';part.style.top=e.clientY+'px';host.append(part);
      const a=i*Math.PI/4,d=18+Math.random()*30;
      part.animate([{transform:'scale(1)'},{transform:'translate('+d*Math.cos(a)+'px,'+d*Math.sin(a)+'px) scale(.4)',opacity:0}],{duration:420}).onfinish=()=>part.remove();
    }
  });
}
// Six independently shaded faces for each voxel part. World units are skin pixels.
const avatar=$('#avatar'), spin=$('#rotation input');
function box(x,y,z,w,h,d,kind){
  const part=document.createElement('div');part.className='part '+kind;
  part.style.transform='translate3d('+x+'em,'+y+'em,'+z+'em)';
  const faces=[[w,h,d,0,0],[d,h,w,90,0],[w,h,d,180,0],[d,h,w,-90,0],[w,d,h,0,90],[w,d,h,0,-90]];
  for(const [width,height,depth,ry,rx] of faces){
    const f=document.createElement('i');
    f.style.cssText='width:'+width+'em;height:'+height+'em;transform:translate(-50%,-50%) rotateY('+ry+'deg) rotateX('+rx+'deg) translateZ('+depth/2+'em)';
    part.append(f);
  }
  avatar.append(part);
}
box(0,-12,0,9,9,9,'hood');
box(0,-2,0,8,11.5,4.4,'torso');
for(const side of [-1,1]){
  box(side*6,-1.7,0,4,11.6,4.4,'arm');
  box(side*2,9.8,side*1.1,3.95,12,4,'leg');
  box(side*2,14.4,side*1.1+.3,4.15,3.4,4.8,'boot');
  box(side*2,-11,4.54,1.9,.92,.16,'eye');
  for(let i=0;i<3;i++)box(side*(2.5-i),-6+i,2.24,1.02,1.8,.15,'sigil');
}
box(0,-3.6,2.25,1.1,1.7,.15,'sigil');
for(let i=0;i<6;i++)box(0,-6+i*3,-3-i*.8,10,3.1,.9,'cape');
function rotate(degrees){
  spin.value=Math.round(((degrees+540)%360+360)%360-180);
  avatar.style.transform='rotateX(-8deg) rotateY('+spin.value+'deg)';
}
rotate(-26);spin.oninput=()=>rotate(+spin.value);
$('#model').onclick=$('#view3d').onclick=()=>{
  viewer.className='model';delete stage.dataset.scene;$('#viewer-title').textContent='Персонаж Vexium';viewer.showModal();
};
function draggable(el,start,move){
  el.addEventListener('pointerdown',e=>{
    if(e.button!==0)return;
    const x=e.clientX,y=e.clientY;
    start();el.setPointerCapture(e.pointerId);
    el.onpointermove=ev=>{if(el.hasPointerCapture(ev.pointerId))move(ev.clientX-x,ev.clientY-y)};
  });
}
let baseAngle;
draggable(stage,()=>baseAngle=+spin.value,dx=>rotate(baseAngle+dx*.9));
const sim=$('.sim');
sim.insertAdjacentHTML('beforeend','<div id="chatline"></div><span id="notice"></span><span id="waypoint">◆ Дом · 128 м</span>');
const defaults={...preview,bright:100,storm:false,hour:0,stamp:true,seconds:false,format:true,point:true,alert:true,scale:100,accent:1,net:false,fx:true};
Object.assign(preview,defaults);
const tips=['Перетаскивай координаты и FPS прямо на изображении.','Попробуй изменить ветер и плотность снежинок.','Нажми на режим сортировки, чтобы изменить порядок.','Включи приближение, затем подбери угол обзора.','Сравни освещение и количество частиц.','Выбери время суток и погоду для этой сцены.','Пример отметки времени перед сообщением.','Пример метки и предупреждения об износе.','Сетевой профиль в этом примере приостанавливает автобег.'];
function enhance(i){
  $('#guide').textContent=tips[i];
  if(i===0)range('scale','Масштаб панелей',60,180,'%',5);
  if(i===4){range('bright','Яркость примера',75,180,'%');switchControl('fx','Частицы снега')}
  if(i===5){range('hour','Время суток',0,23,' ч');switchControl('storm','Снегопад')}
  if(i===6){switchControl('stamp','Время сообщений');switchControl('seconds','Секунды');switchControl('format','Формат 24 часа')}
  if(i===7){switchControl('point','Метка дома');switchControl('alert','Износ вещей')}
  if(i===8){range('accent','Цвет интерфейса',1,6,'');switchControl('net','Сетевой профиль')}
}
const panels=[$('#xyz'),$('#fps')];
function place(el,x,y){
  el.style.left=Math.max(0,Math.min(x,sim.clientWidth-el.offsetWidth))+'px';
  el.style.top=Math.max(0,Math.min(y,sim.clientHeight-el.offsetHeight))+'px';
}
panels.forEach((el,i)=>{
  let x,y;
  el.tabIndex=0;
  draggable(el,()=>{x=el.offsetLeft;y=el.offsetTop},(a,b)=>place(el,x+a,y+b));
  el.onkeydown=e=>{
    if(!e.key.startsWith('Arrow'))return;e.preventDefault();
    place(el,el.offsetLeft+({ArrowLeft:-5,ArrowRight:5}[e.key]||0),el.offsetTop+({ArrowUp:-5,ArrowDown:5}[e.key]||0));
  };
});
function syncScene(){
  const v=preview;
  sim.style.setProperty('--ink',['#b58cff','#63d8c8','#75d69a','#85c9ff','#ffb578','#ff91b1'][v.accent-1]);
  sim.style.setProperty('--size',(v.size*2)+'px');
  $('.cross').style.removeProperty('--size');
  $('.sky').dataset.scene=v.hour<5||v.hour>=21?'night':v.hour<17?'day':'evening';
  $('.sky').style.setProperty('--bright',v.bright+'%');
  if(page===4&&v.fx)snow($('.sim .flakes'),75);
  $('#notice').hidden=!(page===7&&v.alert||page===8&&v.net);
  $('#notice').textContent=page===7?'Прочность кирки · 8%':'Сетевой профиль';
  $('#waypoint').hidden=page!==7||!v.point;
  $('#chatline').hidden=page!==6;
  $('#chatline').textContent=(v.stamp?'['+(v.format?'19':'07')+':42'+(v.seconds?':05':'')+(v.format?'':' PM')+'] ':'')+'<Alex> Привет!';
  panels.forEach(el=>{
    el.style.fontSize=14*v.scale/100+'px';
    if(el.style.left)place(el,el.offsetLeft,el.offsetTop);
  });
}
new ResizeObserver(()=>{if(demo.open)panels.forEach(el=>{if(el.style.left&&!el.hidden)place(el,el.offsetLeft,el.offsetTop)})}).observe(sim);
$('#resetDemo').onclick=()=>{Object.assign(preview,defaults);panels.forEach(el=>el.removeAttribute('style'));selectTab(page)};
