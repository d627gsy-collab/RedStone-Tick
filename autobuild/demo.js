(() => {
  const byId = id => document.getElementById(id);
  const height = byId('height'), build = byId('build'), turn = byId('rotate'), ghost = byId('ghost');
  const blocks = [], ground = [];
  let rotation = 0, preview = true, timer = null;
  const colors = {
    oak:['#f5c282','#cd884c','#995632'],beam:['#b77a4b','#8e5030','#693723'],
    glass:['#fffac1','#ffdc6b','#e89046'],stone:['#abbcc7','#83949f','#606e80'],
    roof:['#52c3a0','#218477','#195e5e'],grass:['#519563','#765334','#503b2b'],
    path:['#e9bc7a','#93613f','#795436'],end:['#ffc26e','#e5914a','#b06138']
  };
  // An eight-layer build, centred around the rotation axis.
  for(let x=-4;x<=4;x++) for(let z=-4;z<=4;z++){
    ground.push({x,z,y:-1,color:x===0 && z>1?'path':'grass'});
    if (Math.abs(x)>3 || Math.abs(z)>2) continue;
    blocks.push({x,z,y:0,color:'stone'});
    if(Math.abs(x)!==3 && Math.abs(z)!==2) continue;
    for(let y=1;y<=3;y++){
      if(x===0 && z===2 && y<=2) continue;
      const post=Math.abs(x)===3 && Math.abs(z)===2;
      const window=y===2 && (Math.abs(x)===2 || z===0);
      blocks.push({x,z,y,color:post?'beam':window?'glass':'oak'});
    }
  }
  for(let y=4;y<8;y++){
    const span=7-y;
    for(let z=-3;z<=3;z++) for(let x=-span;x<=span;x++){
      if(Math.abs(x)===span)blocks.push({x,z,y,color:'roof'});
      else if(Math.abs(z)===2)blocks.push({x,z,y,color:x===0&&y===5?'glass':'oak'});
    }
  }
  function project(b) {
    let {x,z}=b;
    for(let i=0;i<rotation;i++) [x,z]=[-z,x];
    return {...b,u:(x-z)*18,v:(x+z)*9-b.y*19,depth:x+z+b.y};
  }
  function draw(b){
    const future=b.y>=Number(height.value);
    const [top,left,right]=colors[b.color];
    if(future && !preview) return '';
    const pos='translate('+b.u+' '+b.v+')';
    if(future) return '<path transform="'+pos+'" stroke="#8affc5" stroke-opacity=".44" stroke-width=".7" fill="#68faae" fill-opacity=".034" d="M0-9 18 0v19L0 28l-18-9V0ZM-18 0 0 9 18 0M0 9v19"/>';
    return '<g transform="'+pos+'" stroke="#0a1828" stroke-opacity=".22" stroke-width="1"><path fill="'+left+'" d="M-18 0 0 9v19l-18-9Z"/><path fill="'+right+'" d="M0 9 18 0v19L0 28Z"/><path fill="'+top+'" d="M0-9 18 0 0 9-18 0Z"/></g>';
  }
  function render(){
    const n=Number(height.value);
    byId('heightValue').textContent=n+' / 8';
    byId('house').innerHTML=ground.concat(blocks).map(project).sort((a,b)=>a.depth-b.depth).map(draw).join('');
    byId('status').textContent='Блоков установлено · '+blocks.filter(b=>b.y<n).length+' / '+blocks.length;
    ghost.setAttribute('aria-pressed',preview);
    turn.lastChild.textContent=' Поворот '+rotation*90+'°';
    build.textContent=timer?'Пауза':n===8?'Построить заново':n===0?'Начать стройку':'Достроить';
  }
  function stop(){clearInterval(timer);timer=null;}
  height.oninput=()=>{stop();render()};
  turn.onclick=()=>{rotation=(rotation+1)%4;render()};
  ghost.onclick=()=>{preview=!preview;render()};
  build.onclick=()=>{
    if(timer){stop();render();return;}
    if(height.value==='8') height.value=0;
    timer=setInterval(()=>{
      height.value=Number(height.value)+1;
      if(height.value==='8') stop();
      render();
    },480);
    render();
  };
  byId('reset').onclick=()=>{stop();rotation=0;preview=true;height.value=5;render()};
  render();
})();
