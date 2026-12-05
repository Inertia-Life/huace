const lightbox = document.querySelector('.lightbox');
const lightboxImage = lightbox.querySelector('img');
const lightboxTitle = lightbox.querySelector('#lightbox-title');

document.querySelectorAll('[data-screenshot]').forEach((link) => {
  link.addEventListener('click', (event) => {
    if (!lightbox.showModal || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    event.preventDefault();
    lightboxTitle.textContent = link.dataset.screenshot;
    lightboxImage.src = link.href;
    lightboxImage.alt = link.querySelector('img').alt;
    lightbox.showModal();
  });
});

lightbox.querySelector('button').addEventListener('click', () => lightbox.close());
lightbox.addEventListener('click', (event) => {
  if (event.target === lightbox) lightbox.close();
});
lightbox.addEventListener('close', () => lightboxImage.removeAttribute('src'));
