(() => {
  const menu = document.getElementById('menu');
  const nav = document.getElementById('nav');
  if (!menu || !nav) return;
  function showMenu(open) {
    menu.setAttribute('aria-expanded', String(open));
    nav.classList.toggle('open', open);
  }
  menu.addEventListener('click', () => showMenu(!nav.classList.contains('open')));
  document.addEventListener('click', event => {
    if (!menu.contains(event.target) && !nav.contains(event.target)) showMenu(false);
  });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && nav.classList.contains('open')) {
      showMenu(false);
      menu.focus();
    }
  });
  nav.querySelectorAll('a').forEach(link => link.addEventListener('click', () => showMenu(false)));
  const sectionLinks = Array.from(nav.querySelectorAll('a[href^="#"]')).filter(link => document.querySelector(link.hash));
  function markSection() {
    const current = sectionLinks.filter(link => document.querySelector(link.hash).getBoundingClientRect().top <= 114).pop() || sectionLinks[0];
    sectionLinks.forEach(link => link === current ? link.setAttribute('aria-current','location') : link.removeAttribute('aria-current'));
  }
  markSection();
  window.addEventListener('scroll', markSection, {passive:true});
  window.addEventListener('resize', markSection);
})();
