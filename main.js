const $=q=>document.querySelector(q), all=q=>[...document.querySelectorAll(q)];
const home=!!$('#home'), prefix=home?'':'../', local=location.protocol==='file:';
const projects=[['Vexium','клиент интерфейс hud fabric'],['AutoBuild','строительство схемы'],['KillAura','бой атака'],['AutoTotem','бой тотем']];
const href=name=>prefix+name.toLowerCase()+(local?'/index.html':'/');
let fav=[];
try{fav=JSON.parse(localStorage.getItem('rst-fav')||'[]');if(!Array.isArray(fav))fav=[]}catch{}
all('article').forEach(el=>{
 const b=el.querySelector('button'), name=el.dataset.name;
 const state=()=>b.setAttribute('aria-pressed',fav.includes(name));
 state();b.onclick=()=>{
 fav=fav.includes(name)?fav.filter(x=>x!==name):[...fav,name];state();
 try{localStorage.setItem('rst-fav',JSON.stringify(fav))}catch{}
 };
});
if(local)all('a').forEach(a=>{
 const url=a.getAttribute('href');
 if(a.dataset.project)a.href=href(a.dataset.project);
 else if(url.startsWith('../#'))a.href=url.replace('../#','../index.html#');
});
const dialog=$('dialog'),input=$('input'),results=$('#results');
function list(stars=false){
 results.replaceChildren();
 projects.forEach(([name,terms],i)=>{
 if(stars?!fav.includes(name):!(name+' '+terms).toLowerCase().includes(input.value.toLowerCase().trim()))return;
 const a=document.createElement('a');a.className='result p'+i;a.href=href(name);
 const img=document.createElement('i');img.className='mini';a.append(img,name);results.append(a);
 });
 if(!results.children.length){
 const p=document.createElement('p');p.textContent=stars?'Нажми на сердечко в карточке, чтобы сохранить проект.':'Ничего не найдено. Попробуй другое название.';results.append(p);
 }
}
function modal(stars){
 $('#modal').textContent=stars?'Избранное':'Поиск проектов';input.hidden=stars;input.value='';list(stars);dialog.showModal();if(!stars)input.focus()
}
$('#search').onclick=()=>modal(false);
input.oninput=()=>list();input.onkeydown=e=>{if(e.key==='Enter')results.querySelector('a')?.click()};
$('#close').onclick=()=>dialog.close();
const nav=$('nav'),menu=$('#menu');
function toggle(open){nav.classList.toggle('open',open);menu.setAttribute('aria-expanded',open)}
menu.onclick=()=>toggle(!nav.classList.contains('open'));
document.addEventListener('click',e=>{if(!menu.contains(e.target))toggle(false)});
document.addEventListener('keydown',e=>{if(e.key==='Escape')toggle(false);if(e.key==='/'&&!dialog.open&&!e.ctrlKey&&!e.metaKey){e.preventDefault();modal(false)}});
if(home){
 $('#favorites').onclick=()=>modal(true);
 const filters=all('.filters button');
 function filter(b){filters.forEach(x=>x.setAttribute('aria-pressed',x===b));all('article').forEach(a=>a.hidden=b!==filters[0]&&a.dataset.kind!==b.textContent)}
 filters.forEach(b=>b.onclick=()=>filter(b));$('.red').onclick=()=>filter(filters[0]);
 for(let i=0;i<42;i++){
 const dot=document.createElement('i');dot.style.cssText='left:'+Math.random()*100+'%;top:'+Math.random()*105+'%;animation-delay:-'+Math.random()*8+'s';$('.sparks').append(dot);
 }
 const links=all('nav a');
 function scrollspy(){
 let current=links.filter(a=>$(a.hash).getBoundingClientRect().top<=112).pop()||links[0];
 if(scrollY+innerHeight>=document.documentElement.scrollHeight-3)current=links.at(-1);
 links.forEach(a=>a.classList.toggle('on',a===current));
 }
 scrollspy();addEventListener('scroll',scrollspy,{passive:true});
}else all('nav a')[1].classList.add('on');
