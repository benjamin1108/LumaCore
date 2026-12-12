// Make the native poster strip easier to browse with a mouse or a TV remote.
const strip = document.querySelector('#posters')
const arrows = document.querySelector('.arrows')
const [previous, next] = arrows.querySelectorAll('button')

function syncArrows() {
  previous.disabled = strip.scrollLeft < 2
  next.disabled = strip.scrollLeft + strip.clientWidth >= strip.scrollWidth - 2
}

function pagePosters(direction) {
  const pitch = strip.children[1].offsetLeft - strip.children[0].offsetLeft
  const count = Math.max(1, Math.round(strip.clientWidth / pitch))
  strip.scrollBy({left: direction * count * pitch})
}

previous.addEventListener('click', () => pagePosters(-1))
next.addEventListener('click', () => pagePosters(1))
strip.addEventListener('scroll', syncArrows, {passive: true})
window.addEventListener('resize', syncArrows)
arrows.hidden = false
syncArrows()

// Keep the full tour available to readers without JavaScript.
const tour = document.querySelector('#tour')
const tablist = tour.querySelector('[role="tablist"]')
const tabs = Array.from(tablist.querySelectorAll('button'))
const panels = tabs.map(tab => document.getElementById(tab.getAttribute('aria-controls')))
const language = document.querySelector('.language')
const translation = language.getAttribute('href')

function showChapter(index) {
  tabs.forEach((tab, i) => {
    tab.tabIndex = index === i ? 0 : -1
    tab.setAttribute('aria-selected', index === i ? 'true' : 'false')
    panels[i].hidden = index !== i
  })
  // The browser can follow the fragment again after the initial render.
  // Align the whole chapter, including its heading and controls.
  const panel = panels[index]
  const offset = panel.getBoundingClientRect().top - tour.getBoundingClientRect().top
  panel.style.scrollMarginTop = (offset + parseFloat(getComputedStyle(tour).scrollMarginTop)) + 'px'
}

function syncLocation() {
  const anchor = location.hash.slice(1)
  const index = panels.findIndex(panel => panel.id === anchor)
  if (index >= 0 || anchor === 'tour' || anchor === '') {
    showChapter(Math.max(index, 0))
  }
  if (index >= 0) tour.scrollIntoView({behavior: 'instant'})
  language.href = translation + location.hash
}

tabs.forEach((tab, index) => {
  const panel = panels[index]
  panel.setAttribute('role', 'tabpanel')
  panel.setAttribute('aria-labelledby', tab.id)
  panel.tabIndex = 0
  tab.addEventListener('click', () => {
    showChapter(index)
    const hash = '#' + panel.id
    history.replaceState(null, '', hash)
    language.href = translation + hash
  })
})

tablist.addEventListener('keydown', event => {
  const index = tabs.indexOf(event.target)
  if (index < 0) return
  const destination = {
    ArrowLeft: (index + tabs.length - 1) % tabs.length,
    ArrowRight: (index + 1) % tabs.length,
    Home: 0,
    End: tabs.length - 1
  }[event.key]
  if (destination === undefined) return
  event.preventDefault()
  tabs[destination].focus()
  tabs[destination].click()
})

tablist.hidden = false
window.addEventListener('hashchange', syncLocation)
syncLocation()
