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

  // Before/after: the range input drives where the split sits.
  document.querySelectorAll('.compare').forEach(box => {
    const range = box.querySelector('input[type="range"]');
    if (!range) return;
    const set = () => box.style.setProperty('--pos', range.value + '%');
    range.addEventListener('input', set);
    set();
  });
})();
