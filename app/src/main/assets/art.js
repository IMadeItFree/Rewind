'use strict';
const icons={
  photos:'<rect x="3" y="3" width="18" height="18" rx="5"/><circle cx="9" cy="9" r="1.6"/><path d="M4 18l5-5 3 3 5-6 4 5"/>',
  albums:'<path d="M6 6V5c0-1 .9-2 2-2h8c1 0 2 1 2 2v1"/><rect x="2.5" y="7" width="19" height="14" rx="3"/><path d="M8 11h8"/>',
  film:'<rect x="3" y="3" width="18" height="18" rx="4"/><path fill="currentColor" stroke="none" d="M10 7.7v8.6l6.5-4.3Z"/><path d="M3 8h2m14 0h2M3 16h2m14 0h2"/>',
  lock:'<rect x="4" y="10" width="16" height="12" rx="3"/><path d="M7 10V7a5 5 0 0 1 10 0v3M12 15v2"/>',
  add:'<path d="M12 5v14M5 12h14"/>',x:'<path d="M5 5l14 14m0-14L5 19"/>',
  next:'<path d="M9 5l7 7-7 7"/>',back:'<path d="M15 5l-7 7 7 7"/>',up:'<path d="M5 15l7-7 7 7"/>',down:'<path d="M5 9l7 7 7-7"/>',
  arrow:'<path d="M4 12h16M13 5l7 7-7 7"/>',
  search:'<circle cx="10.5" cy="10.5" r="7.5"/><path d="M16 16l5 5"/>',
  folder:'<path d="M2 6a2 2 0 0 1 2-2h6l3 3h7a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2z"/>',
  year:'<rect x="3" y="5" width="18" height="16" rx="3"/><path d="M7 3v4m10-4v4M3 10h18M7 14h1m3 0h1m3 0h1m-9 3h1m3 0h1"/>',
  star:'<path d="M12 21L4 13C-2 6 6 0 12 7c6-7 14-1 8 6Z"/>',
  play:'<path fill="currentColor" d="M6 4.5v15l13-7.5Z"/>',
  tune:'<path d="M3 7h5m4 0h9M3 17h10m4 0h4"/><circle cx="10" cy="7" r="2"/><circle cx="15" cy="17" r="2"/>',
  check:'<path d="M4 12l5.5 5.5L20 6.5"/>',
  info:'<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-9v.15"/>',
  download:'<path d="M12 3v12m-5-5 5 5 5-5M4 16v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3"/>',
  trash:'<path d="M4 6h16M9 6V3h6v3M6 6l1 15h10l1-15m-8 4v7m4-7v7"/>',
  clock:'<circle cx="12" cy="12" r="9"/><path d="M12 6v6l4 2"/>',
  edit:'<path d="M4 16 16 4q1-1 2 0l2 2q1 1 0 2L8 20l-5 1zM14 6l4 4"/>',
  zip:'<path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8zM14 2v6h6M10 3v1m1 2v1m-1 2v1m1 2v1"/><rect x="9" y="15" width="4" height="3" rx="1"/>',
  more:'<path stroke-width="3.5" d="M5 12h.1m6.9 0h.1m6.9 0h.1"/>',
  shine:'<path d="M10 4c.6 6 2 8 8 9-6 1-7.4 2-8 9-1-7-2-8-8-9 6-1 7-3 8-9Zm9-2v6m-3-3h6"/>'
};
function ic(k,s=21){return '<svg width="'+s+'" height="'+s+'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">'+icons[k]+'</svg>'}
const mark='<svg viewBox="0 0 55 43" width="38" height="35" aria-hidden="true"><g transform="rotate(-7 26 21)"><path fill="#F4B938" d="M22 4Q28 0 28 8V35Q28 43 22 39L2 25Q-2 22 2 18Z"/><path fill="#FD7454" d="M47 4Q53 0 53 8V35Q53 43 47 39L27 25Q23 22 27 18Z"/></g></svg>';
const logo='<div class="brand">'+mark+'Rewind</div>';
const art='<div class="collage" aria-hidden="true"><div class="print first"><div></div></div><div class="print second"><div></div></div><div class="print third"><svg viewBox="0 0 240 216" preserveAspectRatio="xMidYMid slice"><defs><linearGradient id="sky" x1="0" y1="0" x2="0" y2="1"><stop stop-color="#ff9a77"/><stop offset=".58" stop-color="#ffe293"/></linearGradient></defs><path fill="url(#sky)" d="M0 0h240v216H0z"/><circle cx="150" cy="89" r="42" fill="#fff5c6"/><path d="m0 105 36-30 23 11 24-22 47 39 28 6 34-27 11 5 37-26v155H0" fill="#a8787a"/><path d="m0 60 24 17 14-3 36 26 47 16 40 9 18-13 30-8 31-23v135H0" fill="#426757"/><path d="M0 125h240v91H0" fill="#62998c"/><path d="M142 127h25l-4 3h18l-30 2 22 3-34 3 29 3-20 3 13 4-30-2 13-3-9-2 9-3-21-2 27-3-16-2 20-2Z" fill="#fff0a7"/><path d="M0 100q43 45 120 50l-38 9 62 6-64 7 160 20v24H0" fill="#234E44"/><path d="M240 127q-39 16-78 27l39 3-24 4 41-1-30 9 52-2z" fill="#24483f"/><g fill="#102f2d"><path d="m26 30-13 45 6-2L6 95l6-1L0 119l8-1L0 143v73h75l-17-52 9 2-15-30 7 1-15-32 8 3-15-31 6 1zM197 170l-7 23 4-2-9 17h-37l-9-8 2 3-14-3-26 2-49-23-52-7v44h240V98l-11 35 3-2-12 23 5-2-13 26 3-1-8 25-7-13 3 1Z"/><path d="m66 95-9 28 4-2-11 24 5-1-12 24 18 2-20 29h58l-23-34 12 3-15-27 8 1-13-21 6 1z"/></g><g fill="none" stroke="#4e4533" stroke-width="1.8" stroke-linecap="round"><path d="M120 40q6 0 8 5 2-5 8-6m-34 15q4 0 6 3 1-4 6-4m39-27 6 3 5-4"/></g></svg><span>the good days.</span></div><span class="tape"></span><span class="deco">✳</span><span class="doodle">✧</span></div>';
