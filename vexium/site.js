const $ = s => document.querySelector(s);
const $$ = s => [...document.querySelectorAll(s)];
const nav = $('nav'), burger = $('#burger');
function menu(open){
  nav.classList.toggle('open', open);
  burger.setAttribute('aria-expanded', open);
  $('#burger use').setAttribute('href', open ? '#close' : '#menu');
}
burger.onclick = () => menu(!nav.classList.contains('open'));
document.addEventListener('click', e => { if (!burger.contains(e.target)) menu(false); });
const links = $$('nav a[href^="#"]');
function highlight(){
  let current = links.findLast(link => $(link.hash).getBoundingClientRect().top <= 114) || links[0];
  if(innerHeight + scrollY >= document.documentElement.scrollHeight-3) current = links.at(-1);
  links.forEach(link => link === current ? link.setAttribute('aria-current','location') : link.removeAttribute('aria-current'));
}
window.addEventListener('scroll', highlight, {passive:true});
window.addEventListener('resize',highlight);
highlight();

const weather = $('.weather'), flakes = $('.hero .flakes');
const reduced = matchMedia('(prefers-reduced-motion: reduce)').matches;
function snow(box,count,wind=20,speed=1){
  box.replaceChildren();
  const h = box.offsetHeight || 250;
  box.style.setProperty('--distance',h+24+'px');
  for(let n=0;n<count;n++){
    const b = document.createElement('b');
    const size = 1+Math.random()*3, duration = (h/65+3)*(5-size*.8)/speed/2;
    b.style.cssText = 'left:'+ (Math.random()*110-5)+'%;width:'+size+'px;height:'+size+'px;opacity:'+(Math.random()*.55+.2)+';--drift:'+(wind*(.5+Math.random()))+'px;animation-duration:'+duration+'s;animation-delay:-'+Math.random()*duration+'s';
    box.append(b);
  }
}
function snowfall(active){
  weather.setAttribute('aria-checked',active);
  snow(flakes,active ? Math.min(110,Math.floor(innerWidth/13)) : 0,50);
}
snowfall(!reduced);
weather.onclick = () => snowfall(weather.getAttribute('aria-checked') !== 'true');
new ResizeObserver(()=>{if(weather.getAttribute('aria-checked')==='true') flakes.style.setProperty('--distance',flakes.offsetHeight+24+'px')}).observe(flakes);

const demo = $('#demo'), catalog = $('#catalog'), search = $('#search');
$$('dialog').forEach(dialog => {
  dialog.querySelector('.close').onclick = () => dialog.close();
  dialog.addEventListener('click',e=>{
    if(e.target!==dialog)return;
    const rect=dialog.getBoundingClientRect();
    if(e.clientX<rect.left||e.clientX>rect.right||e.clientY<rect.top||e.clientY>rect.bottom)dialog.close();
  });
});
$$('[data-source]').forEach(btn=>btn.onclick=()=>$('#source').showModal());
document.addEventListener('keydown',e=>{
  if(e.key==='Escape') menu(false);
  if(e.code==='ShiftRight' && !e.repeat && !e.ctrlKey && !e.altKey && !e.metaKey && !e.target.matches('input')){
    if(demo.open)demo.close();
    else if(!$('dialog[open]'))openDemo(0);
  }
});

const groups = [
  ['Движение и камера','Автобег (AutoSprint), пауза с предметом, бег в воде, подбор инструмента (AutoTool), защита изношенных инструментов, приближение (Zoom) и угол обзора.'],
  ['Графика','Полная яркость (FullBright), экономия ресурсов (FPS Optimizer), количество частиц, дальность существ, направление звука и сила осадков.'],
  ['Мир','Локальное время (Time Changer), остановка часов, плавная смена времени суток и погода (Weather Changer). Можно выбрать ясное небо, дождь, грозу или снег.'],
  ['Студия снега','Лёгкий снегопад, ровный снег или метель. Настройки покрова, плотности, радиуса, скорости падения, ветра и порывов. Адаптивное качество, иней и холодные тени.'],
  ['Инвентарь','Сортировка (AutoSort) по типу, категории, редкости, количеству, стопке или имени. Объединение стопок, закрепление ячеек и поиск предметов. В одиночной игре доступны автопитание (AutoEat) и авторыбалка (AutoFish).'],
  ['Редактор HUD','Перетаскивание и масштаб панелей. Координаты, счётчик и график FPS, таймер сеанса, клавиши, броня, предметы, погода, часы, эффекты зелий, память, место смерти и свой прицел.'],
  ['Чат','Время сообщений, отметки у системных сообщений, секунды, формат часов и цвет времени.'],
  ['Сервисы','Метки с координатами, галерея снимков, история уведомлений, назначения клавиш, оповещения об износе снаряжения и голоде.'],
  ['Настройки','Профили, клавиши, избранное, сетевой профиль, плавные анимации, шесть цветов интерфейса и сброс настроек.']
];
function normalize(s){return s.toLowerCase().replaceAll('ё','е').trim()}
function filter(){
  const q=normalize(search.value), r=$('#results');
  r.replaceChildren();
  groups.filter(g=>normalize(g.join(' ')).includes(q)).forEach(([name,desc])=>{
    const article=document.createElement('article');
    article.className='group';
    const title=document.createElement('h3'), text=document.createElement('p');
    title.textContent=name; text.textContent=desc;article.append(title,text);r.append(article);
  });
  if(!r.childElementCount)r.textContent='Совпадений нет. Попробуй «снег», «HUD» или «Zoom».';
  r.scrollTop=0;
}
$('#browse').onclick=()=>{search.value='';filter();catalog.showModal();search.focus()};
search.oninput=filter;

const preview = {coords:true,fps:true,size:8,density:66,wind:18,speed:100,merge:false,order:0,run:false,zoom:false,fov:40};
const controls = $('#controls'), tabs = $('#tabs');
let page=0;
const tabNames=['HUD','Снег','Инвентарь','Движение','Графика','Мир','Чат','Сервисы','Настройки'];
function switchControl(key,caption){
  const btn = document.createElement('button');
  btn.setAttribute('role','switch');btn.setAttribute('aria-checked',preview[key]);
  btn.textContent=caption;
  const track=document.createElement('span');track.className='track';btn.append(track);
  btn.onclick=()=>{preview[key]=!preview[key];btn.setAttribute('aria-checked',preview[key]);render()};
  controls.append(btn);
}
function range(key,caption,min,max,unit='%',step=1){
  const label=document.createElement('label'), desc=document.createElement('span'), output=document.createElement('output'), input=document.createElement('input');
  desc.textContent=caption;desc.append(output);
  input.type='range';input.min=min;input.max=max;input.step=step;input.value=preview[key];
  input.setAttribute('aria-label',caption);
  output.textContent=preview[key]+unit;
  input.oninput=()=>{preview[key]=Number(input.value);output.textContent=preview[key]+unit;render()};
  label.append(desc,input);controls.append(label);
}
function inventory(){
  const slots=$('#slots');
  slots.replaceChildren();
  let items=[[2,6],[1,8],[0,2],[3,1],[2,9],[1,3],[0,7]];
  if(preview.merge)items=[[2,15],[1,11],[0,9],[3,1]];
  if(preview.order===1)items.sort(([a],[b])=>a-b);
  if(preview.order===2)items.sort((a,b)=>b[1]-a[1]);
  for(let i=0;i<7;i++){
    const cell=document.createElement('span');
    if(items[i]){
      const [id,count]=items[i];
      cell.dataset.demo=id;
      cell.innerHTML='<i class="item"></i><small>'+count+'</small>';
      cell.setAttribute('aria-label',['Сердце','Снежинка','Сундук','Ботинки'][id]+' × '+count);
    }
    slots.append(cell);
  }
}
function render(){
  $('#xyz').hidden=!preview.coords;
  $('#fps').hidden=!preview.fps;
  $('#sprint').hidden=page!==3||!preview.run||preview.net;

  snow($('.sim .flakes'),[1,5].includes(page)&&(page===1||preview.storm)?Math.round(preview.density*1.6):0,preview.wind,preview.speed/100);
  syncScene();if(page===2)inventory();else $('#slots').replaceChildren();
  $('.sky').style.transform='scale('+(page===3&&preview.zoom?90/preview.fov:1)+')';
}
function selectTab(i){
  page=i;
  [...tabs.children].forEach((btn,idx)=>btn.setAttribute('aria-pressed',idx===i));
  controls.replaceChildren();
  if(i===0){
    switchControl('coords','Координаты');switchControl('fps','Счётчик FPS');range('size','Размер прицела',2,12,'');
  }else if(i===1){
    range('density','Плотность',0,150, '%',5);range('wind','Ветер',-100,100,'% ',5);range('speed','Скорость падения',40,200,'%',5);
  }else if(i===2){
    switchControl('merge','Объединять стопки');
    const btn=document.createElement('button'), style=document.createElement('span');
    btn.textContent='Сортировка';style.className='option';btn.append(style);
    const modes=['Вручную','По типу','По количеству'];
    style.textContent=modes[preview.order];
    btn.onclick=()=>{preview.order=(preview.order+1)%3;style.textContent=modes[preview.order];render()};
    controls.append(btn);
  }else if(i===3){
    switchControl('run','Автобег');switchControl('zoom','Приближение');range('fov','Угол обзора',30,90,'°');
  }
  enhance(i);render();
}
tabNames.forEach((name,i)=>{
  const btn=document.createElement('button');btn.textContent=name;btn.onclick=()=>selectTab(i);tabs.append(btn);
});
function openDemo(i){demo.showModal();selectTab(i);demo.scrollTop=0}
$$('.actions [data-demo],.cards [data-demo]').forEach(btn=>btn.onclick=()=>openDemo(Number(btn.dataset.demo)));
