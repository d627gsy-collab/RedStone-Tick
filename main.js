(() => {
  const $ = query => document.querySelector(query);
  const projects = [
    {name:'Vexium',slug:'vexium',desc:'6.0.0 · Fabric',terms:'клиент интерфейс hud fabric мод графика'},
    {name:'AutoBuild',slug:'autobuild',desc:'2.0.0 · Fabric',terms:'строительство схемы чертеж мод fabric'},
    {name:'Сервер RedStone Tick',slug:'mc',desc:'mc.redstonetick.fun:25618',terms:'minecraft mc ip порт подключение игра сервер redstone tick'}
  ];
  const mods = projects.slice(0,2).map(p=>p.name);
  let fav = [];
  try {
    const stored = JSON.parse(localStorage.getItem('rst-fav') || '[]');
    if (Array.isArray(stored)) fav = stored.filter(name => mods.includes(name));
    localStorage.setItem('rst-fav',JSON.stringify(fav));
  } catch (_) {}
  document.querySelectorAll('article[data-name]').forEach(el => {
    const button = el.querySelector('.heart');
    const name = el.dataset.name;
    function state() { button.setAttribute('aria-pressed',String(fav.includes(name))); }
    state();
    button.onclick = () => {
      fav = fav.includes(name) ? fav.filter(x=>x!==name) : [...fav,name];
      state();
      try { localStorage.setItem('rst-fav',JSON.stringify(fav)); } catch (_) {}
    };
  });

  const dialog = $('dialog');
  const input = dialog.querySelector('input');
  const results = $('#results');
  function list(stars=false) {
    results.replaceChildren();
    const query = input.value.toLowerCase().trim();
    projects.forEach(project => {
      if (stars ? !fav.includes(project.name) : !(project.name+' '+project.desc+' '+project.terms).toLowerCase().includes(query)) return;
      const link = document.createElement('a');
      link.className = 'result';
      link.href = project.slug+'/index.html';
      const img = document.createElement('img');
      img.src = project.slug+'/thumb.webp';
      img.alt = '';
      const text = document.createElement('span');
      const name = document.createElement('strong');
      const desc = document.createElement('small');
      name.textContent = project.name;
      desc.textContent = project.desc;
      text.append(name,desc);
      link.append(img,text);
      results.append(link);
    });
    if(!results.children.length) {
      const p = document.createElement('p');
      p.textContent = stars ? 'Нажми на сердечко в карточке, чтобы сохранить мод.' : 'Ничего не найдено. Попробуй другое название или IP сервера.';
      results.append(p);
    }
  }
  function modal(stars) {
    $('#modal').textContent = stars ? 'Избранное' : 'Поиск';
    input.hidden = stars;
    input.value = '';
    list(stars);
    if (!dialog.open) dialog.showModal();
    if (!stars) input.focus();
  }
  $('#search').onclick = () => modal(false);
  $('#favorites').onclick = () => modal(true);
  input.oninput = () => list();
  input.onkeydown = event => {
    if (event.key==='Enter') results.querySelector('a')?.click();
  };
  $('#close').onclick = () => dialog.close();
  dialog.addEventListener('click',event => {
    if (event.target!==dialog) return;
    const rect = dialog.getBoundingClientRect();
    if(event.clientX<rect.left||event.clientX>rect.right||event.clientY<rect.top||event.clientY>rect.bottom) dialog.close();
  });
  document.addEventListener('keydown',event => {
    if(event.key==='/'&&!dialog.open&&!event.ctrlKey&&!event.metaKey&&!event.target.matches('input,textarea,[contenteditable]')) {
      event.preventDefault();
      modal(false);
    }
  });
  if(!matchMedia('(prefers-reduced-motion: reduce)').matches) {
    for(let i=0;i<34;i++){
      const dot=document.createElement('i');
      dot.style.cssText='left:'+Math.random()*100+'%;top:'+Math.random()*105+'%;animation-delay:-'+Math.random()*8+'s';
      $('.sparks').append(dot);
    }
  }
})();
