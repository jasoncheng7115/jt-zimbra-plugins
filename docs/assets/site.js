// jt-zimbra-plugins pages — shared script. Every page defines T = { en: {...}, 'zh-TW': {...}, ja: {...} } before this file.
//   data-t="key"     text of the element (textContent)
//   data-th="key"    HTML of the element (only static strings from T, never user input)
//   data-ta="key"    aria-label
//   data-doc="path"  link to a Markdown file on GitHub in the page language: path + ('' | '_zh-TW' | '_ja') + '.md'
//   a[data-shot]     screenshot: shots/<lang>/<name>.webp, opens large in the page
//   .v-cur           filled with the version on the hero badge (.hero .ver)
'use strict'
const REPO = 'https://github.com/jasoncheng7115/jt-zimbra-plugins'
const SUFFIX = { en: '', 'zh-TW': '_zh-TW', ja: '_ja' }
// one file per language (tools/build_pages.py): its head (title, description, preview card) is in that language
const FILE = { en: '', 'zh-TW': 'zh-TW.html', ja: 'ja.html' }

function pick() {
  const q = new URLSearchParams(location.search).get('lang')
  if (T[q]) return q
  const own = document.documentElement.dataset.pageLang   // zh-TW.html / ja.html open in their own language
  if (T[own]) return own
  let s = null
  try { s = localStorage.getItem('jt-zp-lang') } catch (e) { /* storage blocked */ }
  if (T[s]) return s
  const n = (navigator.language || 'en').toLowerCase()
  return n.startsWith('zh') ? 'zh-TW' : n.startsWith('ja') ? 'ja' : 'en'
}

const badge = document.querySelector('.hero .ver')
if (badge) for (const el of document.querySelectorAll('.v-cur')) el.textContent = badge.textContent.trim().replace(/^v/, '')

function tr(d, k) { return d[k] !== undefined ? d[k] : (T.en[k] !== undefined ? T.en[k] : '') }

function apply(lang) {
  const d = T[lang]
  document.documentElement.lang = lang
  for (const el of document.querySelectorAll('[data-t]')) el.textContent = tr(d, el.dataset.t)
  for (const el of document.querySelectorAll('[data-th]')) el.innerHTML = tr(d, el.dataset.th)
  for (const el of document.querySelectorAll('[data-ta]')) el.setAttribute('aria-label', tr(d, el.dataset.ta))
  for (const a of document.querySelectorAll('a[data-doc]')) a.href = REPO + '/blob/main/' + a.dataset.doc + SUFFIX[lang] + '.md' + (a.dataset.hash || '')
  for (const a of document.querySelectorAll('a[data-page]')) a.href = a.dataset.page + FILE[lang]
  for (const a of document.querySelectorAll('a[data-shot]')) {
    const src = 'shots/' + lang + '/' + a.dataset.shot + '.webp'
    const img = a.querySelector('img')
    img.src = src; a.href = src
    img.alt = tr(d, a.dataset.cap || '')
  }
  for (const b of document.querySelectorAll('#lang-menu button')) b.setAttribute('aria-checked', b.dataset.lang === lang ? 'true' : 'false')
  document.getElementById('lang-cur').textContent = { en: 'EN', 'zh-TW': '繁中', ja: '日本語' }[lang]
  if (d.title) document.title = d.title
  if (typeof carCaption === 'function') carCaption()
  try { localStorage.setItem('jt-zp-lang', lang) } catch (e) { /* storage blocked */ }
  // the address follows the language, so a copied link opens (and previews) in the same language
  const u = new URL(location.href)
  u.searchParams.delete('lang')
  u.pathname = u.pathname.replace(/[^/]*$/, FILE[lang])
  history.replaceState(null, '', u)
}

// language menu: Escape, a click outside or picking a language closes it
const langBtn = document.getElementById('lang-btn'), langMenu = document.getElementById('lang-menu')
function langOpen(open, focus) {
  langMenu.hidden = !open
  langBtn.setAttribute('aria-expanded', open ? 'true' : 'false')
  if (open && focus) (langMenu.querySelector('[aria-checked="true"]') || langMenu.querySelector('button')).focus()
  if (!open && focus) langBtn.focus()
}
langBtn.addEventListener('click', () => langOpen(langMenu.hidden, true))
for (const b of langMenu.querySelectorAll('button')) b.addEventListener('click', () => { apply(b.dataset.lang); langOpen(false, true) })
langMenu.addEventListener('keydown', (e) => {
  const items = [...langMenu.querySelectorAll('button')], i = items.indexOf(document.activeElement)
  if (e.key === 'Escape') { e.preventDefault(); langOpen(false, true) }
  else if (e.key === 'ArrowDown') { e.preventDefault(); items[(i + 1) % items.length].focus() }
  else if (e.key === 'ArrowUp') { e.preventDefault(); items[(i - 1 + items.length) % items.length].focus() }
})
document.addEventListener('click', (e) => { if (!langMenu.hidden && !e.target.closest('.lang')) langOpen(false, false) })

// screenshots open large in the page; X, Escape or a click outside the picture closes it
const lb = document.getElementById('lb')
if (lb) {
  for (const a of document.querySelectorAll('a[data-shot]')) a.addEventListener('click', (e) => {
    if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || !lb.showModal) return
    e.preventDefault()
    const img = a.querySelector('img')
    document.getElementById('lb-img').src = a.href
    document.getElementById('lb-img').alt = img.alt
    document.getElementById('lb-title').textContent = img.alt
    document.getElementById('lb-open').href = a.href
    lb.showModal()
    lb.querySelector('.lb-body').scrollTop = 0
    document.body.classList.add('lb-on')
  })
  document.getElementById('lb-x').addEventListener('click', () => lb.close())
  lb.addEventListener('click', (e) => { if (e.target === lb || e.target.classList.contains('lb-body')) lb.close() })
  lb.addEventListener('close', () => { document.body.classList.remove('lb-on'); document.getElementById('lb-img').removeAttribute('src') })
}

// hero carousel (optional): every 6 s, paused under the pointer or focus and when motion is reduced
const car = document.getElementById('car')
let carCaption = null
if (car) {
  const slides = [...car.querySelectorAll('.car-slide')], dots = [...car.querySelectorAll('.car-dots button')]
  let at = 0, timer = null, hold = false
  const still = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches
  carCaption = () => { const d = T[document.documentElement.lang] || T.en; document.getElementById('car-cap').textContent = tr(d, slides[at].dataset.cap) }
  const show = (i) => {
    at = (i + slides.length) % slides.length
    slides.forEach((s, k) => { s.classList.toggle('on', k === at); s.toggleAttribute('aria-hidden', k !== at); s.tabIndex = k === at ? 0 : -1 })
    dots.forEach((b, k) => b.setAttribute('aria-current', k === at ? 'true' : 'false'))
    carCaption()
  }
  const start = () => { clearInterval(timer); if (!still && slides.length > 1) timer = setInterval(() => { if (!hold && !document.hidden) show(at + 1) }, 6000) }
  document.getElementById('car-prev').addEventListener('click', () => { show(at - 1); start() })
  document.getElementById('car-next').addEventListener('click', () => { show(at + 1); start() })
  dots.forEach((b) => b.addEventListener('click', () => { show(Number(b.dataset.i)); start() }))
  car.addEventListener('mouseenter', () => { hold = true }); car.addEventListener('mouseleave', () => { hold = false })
  car.addEventListener('focusin', () => { hold = true }); car.addEventListener('focusout', () => { hold = false })
  car.addEventListener('keydown', (e) => {
    if (e.key === 'ArrowLeft') { e.preventDefault(); show(at - 1); start() }
    else if (e.key === 'ArrowRight') { e.preventDefault(); show(at + 1); start() }
  })
  start()
}

// copy a block of commands (without the comment lines)
for (const b of document.querySelectorAll('button.copy')) b.addEventListener('click', async () => {
  const text = b.parentElement.querySelector('pre').innerText.split('\n').filter((l) => l.trim() && !l.trim().startsWith('#')).join('\n')
  try { await navigator.clipboard.writeText(text) } catch (e) { return }
  const d = T[document.documentElement.lang] || T.en
  b.textContent = tr(d, 'copied'); b.classList.add('done')
  setTimeout(() => { b.textContent = tr(d, 'copy'); b.classList.remove('done') }, 1600)
})

apply(pick())
