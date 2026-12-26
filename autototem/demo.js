(() => {
  const byId=id=>document.getElementById(id);
  const modes=Array.from(document.querySelectorAll('[data-choice="order"]'));
  const delays=Array.from(document.querySelectorAll('[data-choice="delay"]'));
  let preferred,delay,hotbar,bag,inHand;
  function settings(){
    modes.forEach((b,i)=>b.setAttribute('aria-pressed',i===preferred));
    delays.forEach(b=>b.setAttribute('aria-pressed',Number(b.textContent)===delay));
    const text='enabled=true\nhotbarFirst='+(preferred===0)+'\nretryDelayTicks='+delay+'\n';
    byId('config').href='data:text/plain;charset=utf-8,'+encodeURIComponent(text);
  }
  function slots(id,list){
    byId(id).innerHTML=list.map(present=>'<i aria-hidden="true" class="'+(present?'stock':'')+'"></i>').join('');
    byId(id).setAttribute('aria-label','Тотемов — '+list.filter(Boolean).length);
  }
  function render(message){
    slots('offhand',[inHand]);slots('hotbar',hotbar);slots('bag',bag);
    const count=[...hotbar,...bag,inHand].filter(Boolean).length;
    byId('status').textContent=message+' · Осталось '+count;
    byId('use').disabled=!inHand;
    byId('use').textContent=inHand?'Использовать':'Тотемы закончились';
  }
  function reset(){
    preferred=0;delay=2;inHand=true;
    hotbar=[false,true,false,false,true];bag=[true,false,true,false,false];
    settings();render('Тотем экипирован');
  }
  modes.forEach((b,i)=>b.onclick=()=>{preferred=i;settings()});
  delays.forEach(b=>b.onclick=()=>{delay=Number(b.textContent);settings()});
  byId('use').onclick=()=>{
    const source=(preferred?[bag,hotbar]:[hotbar,bag]).find(list=>list.includes(true));
    inHand=!!source;
    if(source)source[source.indexOf(true)]=false;
    render(!source?'Вторая рука пуста':source===bag?'Замена из инвентаря':'Замена из хотбара');
  };
  byId('reset').onclick=reset;
  reset();
})();
