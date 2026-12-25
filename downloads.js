// Keep native downloads on static hosts that do not support HEAD.
const jarLink = document.querySelector('a[download][href$=".jar"]');
if (jarLink && /^https?:$/.test(location.protocol)) {
  fetch(jarLink.href, {method: 'HEAD', cache: 'no-store'}).then(response => {
    if (response.status !== 404 && response.status !== 410 &&
        !(response.ok && response.headers.get('content-type')?.startsWith('text/html'))) return;
    document.addEventListener('click', event => {
      const link = event.target.closest('a[download]');
      if (!link || link.href !== jarLink.href) return;
      event.preventDefault();
      const scope = link.closest('dialog, .note') || document;
      const status = scope.querySelector('[data-jar-status]') || link.parentElement.appendChild(document.createElement('span'));
      status.dataset.jarStatus = '';
      status.setAttribute('role', 'status');
      status.textContent = 'Сборка пока недоступна. Попробуй позже.';
    });
  }).catch(() => {});
}
