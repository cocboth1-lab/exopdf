// ExoPdf site: tool demos and the before/after slider.
(() => {
  // Demos animate only while on screen, and never under reduced motion.
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (!still && 'IntersectionObserver' in window) {
    const seen = new IntersectionObserver(entries => {
      for (const e of entries) e.target.classList.toggle('on', e.isIntersecting);
    }, { threshold: 0.4 });
    document.querySelectorAll('[data-demo]').forEach(d => seen.observe(d));
  }

  // Before/after: the range input drives where the split sits. Pointer events
  // move it from anywhere on the box (iPhone Safari only drags the native thumb).
  document.querySelectorAll('.compare').forEach(box => {
    const range = box.querySelector('input[type="range"]');
    if (!range) return;
    const set = () => box.style.setProperty('--pos', range.value + '%');
    const follow = e => {
      const r = box.getBoundingClientRect();
      range.value = Math.round(Math.min(100, Math.max(0, (e.clientX - r.left) / r.width * 100)));
      set();
    };
    let dragging = false;
    box.addEventListener('pointerdown', e => {
      dragging = true;
      box.setPointerCapture(e.pointerId);
      follow(e);
    });
    box.addEventListener('pointermove', e => { if (dragging) follow(e); });
    box.addEventListener('pointerup', () => { dragging = false; });
    box.addEventListener('pointercancel', () => { dragging = false; });
    range.addEventListener('input', set);
    set();
  });
})();
