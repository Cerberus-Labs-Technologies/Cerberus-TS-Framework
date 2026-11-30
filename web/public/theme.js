// Same-origin blocking script: restore the theme before the first paint, with strict CSP.
(() => {
  let choice = 'system';
  try { const saved = localStorage.getItem('cerberus-theme'); if (['light', 'dark', 'system'].includes(saved)) choice = saved; } catch {}
  const dark = choice === 'dark' || choice === 'system' && matchMedia('(prefers-color-scheme: dark)').matches;
  document.documentElement.classList.toggle('dark', dark);
  document.documentElement.dataset.themeChoice = choice;
  document.documentElement.style.colorScheme = dark ? 'dark' : 'light';
})();
