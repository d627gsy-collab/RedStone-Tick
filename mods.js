(() => {
  const button = document.querySelector('#menu');
  const nav = document.querySelector('nav');
  const links = Array.from(nav.querySelectorAll('a[href^="#"]'));
  function menu(open) {
    button.setAttribute('aria-expanded', open);
    nav.classList.toggle('open', open);
  }
  button.onclick = () => menu(!nav.classList.contains('open'));
  document.addEventListener('click', event => { if (!button.contains(event.target)) menu(false); });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && nav.classList.contains('open')) {
      menu(false);
      button.focus();
    }
  });
  function markSection() {
    const current = links.filter(a => document.querySelector(a.hash).getBoundingClientRect().top <= 114).pop() || links[0];
    links.forEach(a => a === current ? a.setAttribute('aria-current', 'location') : a.removeAttribute('aria-current'));
  }
  markSection();
  window.addEventListener('scroll', markSection, {passive:true});
  window.addEventListener('resize', markSection);

  const particles = document.querySelector('.particles');
  const fx = document.querySelector('#fx');
  for (let i = 0; i < 38; i++) {
    const dot = document.createElement('b');
    dot.style.cssText = 'left:'+(42+Math.random()*58)+'%;top:'+(Math.random()*96+15)+'%;animation-delay:-'+Math.random()*9+'s;animation-duration:'+(5+Math.random()*5)+'s';
    particles.append(dot);
  }
  function toggleFX(enabled) {
    fx.setAttribute('aria-pressed', enabled);
    particles.hidden = !enabled;
  }
  toggleFX(!matchMedia('(prefers-reduced-motion: reduce)').matches);
  fx.onclick = () => toggleFX(particles.hidden);
})();
