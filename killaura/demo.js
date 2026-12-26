(() => {
  const radar=document.getElementById('radar');
  const range=document.getElementById('radius');
  const buttons=Array.from(document.querySelectorAll('[data-choice="priority"]'));
  const targets=[
    {name:'А',x:-1.6,y:-1.1,hp:18},
    {name:'Б',x:2.4,y:1.55,hp:6},
    {name:'В',x:.4,y:-3.2,hp:12}
  ];
  targets.forEach(t=>{
    t.distance=Math.hypot(t.x,t.y);
    t.angle=Math.acos(-t.y/t.distance);
  });
  const bases=[1,2,3,4,5,6].map(n=>'<circle r="'+(n*21)+'" fill="none" stroke="#ffffff22" stroke-dasharray="3 4"/>').join('');
  let priority=0;
  function refresh(){
    const radius=Number(range.value);
    const criterion=['distance','hp','angle'][priority];
    const target=targets.filter(t=>t.distance<=radius).sort((a,b)=>a[criterion]-b[criterion])[0];
    const fmt=n=>n.toFixed(1).replace('.',',');
    document.getElementById('radiusValue').textContent=fmt(radius);
    buttons.forEach((b,i)=>b.setAttribute('aria-pressed',priority===i));
    let image=bases+'<path stroke="#ffffff33" d="M0-126V126M-126 0H126"/><circle r="'+radius*21+'" stroke="#ff686c" stroke-width="1.5" fill="#ff314519"/><path fill="#fff" d="M0 -9 6 6 0 3-6 6Z"/>';
    if(target) image+='<path stroke="#ff898b" stroke-dasharray="3 4" d="M0 0L'+target.x*21+' '+target.y*21+'"/>';
    targets.forEach(t=>{
      const active=t===target;
      const color=active?'#ff6469':t.distance<=radius?'#fff':'#9a8b94';
      image+='<g transform="translate('+t.x*21+' '+t.y*21+')" fill="'+color+'">'+
       (active?'<circle r="13" fill="#ff536933" stroke="#ff7f80"/>':'')+
       '<rect x="-5" y="-5" width="10" height="10" rx="1"/><text y="-19" text-anchor="middle" font-family="Label,sans-serif" font-weight="700" font-size="12">'+t.name+' · '+t.hp+' HP</text></g>';
    });
    radar.innerHTML=image;
    document.getElementById('status').textContent=target?'Цель '+target.name+'  ·  '+fmt(target.distance)+' бл.  ·  '+target.hp+' HP':'В радиусе нет целей';
  }
  buttons.forEach((b,i)=>b.onclick=()=>{priority=i;refresh()});
  range.oninput=refresh;
  document.getElementById('reset').onclick=()=>{priority=0;range.value=3.5;refresh()};
  refresh();
})();
