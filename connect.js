(() => {
  document.querySelectorAll('[data-copy-box]').forEach(box => {
    const input = box.querySelector('input');
    const button = box.querySelector('[data-copy]');
    const label = button.querySelector('[data-copy-text]');
    const status = box.querySelector('.copy-status');
    const original = label.textContent;
    let timer;
    input.addEventListener('click', () => input.select());
    button.addEventListener('click', async () => {
      clearTimeout(timer);
      let copied = false;
      try {
        if (navigator.clipboard && window.isSecureContext) {
          await navigator.clipboard.writeText(input.value);
          copied = true;
        }
      } catch (_) {}
      if (!copied) {
        input.focus();
        input.select();
        input.setSelectionRange(0, input.value.length);
        try { copied = document.execCommand('copy'); } catch (_) {}
        if (copied) button.focus();
      }
      button.dataset.copied = String(copied);
      label.textContent = copied ? 'Скопировано!' : original;
      status.textContent = copied ? 'Адрес с портом скопирован.' : 'Адрес выделен. Скопируй его вручную.';
      timer = setTimeout(() => {
        button.dataset.copied = 'false';
        label.textContent = original;
        status.textContent = '';
      }, 4000);
    });
  });
})();
