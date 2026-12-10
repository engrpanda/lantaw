/*
 * Draws the classroom tools over the video. Used by the browser receiver and by
 * the desktop app (desktop/board.js is a copy; a test keeps them the same).
 * The messages are described in core/.../Board.kt, and the Android version of
 * this drawing is BoardView.kt.
 * Old TV browsers run this, so it must stay ES5.
 */
/* exported LantawBoard */
function LantawBoard(canvas) {
  'use strict';

  var MAX_POINTS = 100000;
  var MAX_IMAGE_CHARS = 4000000;
  var ink = document.createElement('canvas'); /* its own layer, so the eraser leaves the paper */
  var state;
  var width = 0;
  var height = 0;
  var left = 0;
  var top = 0;
  var boardWidth = 0;
  var boardHeight = 0;
  var drawTimer = null;
  var tickTimer = null;

  function fresh() {
    return {
      shown: false, blank: false, paper: 'blank', page: 1, pages: 1, strokes: [], points: 0,
      laser: null, timer: null, slide: null, incoming: '', spot: null, reveal: null
    };
  }

  function apply(m) {
    if (m.op === 'show') {
      state.shown = !!m.on;
    } else if (m.op === 'blank') {
      state.blank = !!m.on;
    } else if (m.op === 'page') {
      state.paper = m.paper;
      state.page = m.n;
      state.pages = m.of;
      state.strokes = [];
      state.points = 0;
      state.slide = null;
      state.incoming = '';
    } else if (m.op === 'image') {
      if (m.part === 0) { state.incoming = ''; }
      if (state.incoming.length + m.data.length <= MAX_IMAGE_CHARS) { state.incoming += m.data; }
      if (m.part === m.parts - 1) {
        state.slide = new window.Image();
        state.slide.onload = soon;
        state.slide.src = 'data:image/jpeg;base64,' + state.incoming;
        state.incoming = '';
      }
    } else if (m.op === 'spot') {
      state.spot = m.on ? { x: m.x, y: m.y } : null;
    } else if (m.op === 'shade') {
      state.reveal = m.on ? m.reveal : null;
    } else if (m.op === 'draw' && m.points && state.points + m.points.length / 2 <= MAX_POINTS) {
      var stroke = state.strokes[state.strokes.length - 1];
      if (!stroke || stroke.id !== m.id) {
        stroke = { id: m.id, tool: m.tool, color: m.color, points: [] };
        state.strokes.push(stroke);
      }
      for (var i = 0; i < m.points.length; i++) { stroke.points.push(m.points[i]); }
      state.points += m.points.length / 2;
    } else if (m.op === 'laser') {
      state.laser = m.on ? { x: m.x, y: m.y } : null;
    } else if (m.op === 'timer') {
      state.timer = m.mode === 'down' || m.mode === 'up' ?
        { mode: m.mode, seconds: m.seconds || 0, since: new Date().getTime() } : null;
    }
    soon();
  }

  /* Many small messages arrive while drawing; redraw at most 30 times a second. */
  function soon() {
    if (!drawTimer) { drawTimer = setTimeout(render, 33); }
  }

  function resize() {
    var w = canvas.parentNode.clientWidth || window.innerWidth;
    var h = canvas.parentNode.clientHeight || window.innerHeight;
    if (w !== width || h !== height) {
      width = canvas.width = ink.width = w;
      height = canvas.height = ink.height = h;
    }
    boardWidth = Math.min(width, height * 16 / 9);
    boardHeight = boardWidth * 9 / 16;
    left = (width - boardWidth) / 2;
    top = (height - boardHeight) / 2;
  }

  function render() {
    drawTimer = null;
    clearTimeout(tickTimer);
    var active = state.blank || state.shown || state.timer;
    canvas.style.display = active ? 'block' : 'none';
    if (!active) { return; }
    resize();
    var g = canvas.getContext('2d');
    g.clearRect(0, 0, width, height);
    if (state.blank) {
      g.fillStyle = '#0D2B45';
      g.fillRect(0, 0, width, height);
      text(g, 'Eyes on the teacher', width / 2, height / 2, boardWidth / 16, '#fff');
    } else if (state.shown) {
      /* "none" is drawing over the document camera: no paper behind the ink. */
      if (state.paper !== 'none') {
        g.fillStyle = '#000';
        g.fillRect(0, 0, width, height);
        if (state.paper === 'slide') { slide(g); } else { paper(g); }
      }
      strokes(g);
      /* Never over a file: it would cover the teacher's own page. */
      if (state.pages > 1 && state.paper !== 'slide') {
        text(g, state.page + ' / ' + state.pages, left + boardWidth * 0.945, top + boardHeight * 0.965, boardWidth / 45, '#6E7882');
      }
      shade(g);
      spotlight(g);
      laser(g);
    }
    if (state.timer) {
      timer(g);
      tickTimer = setTimeout(render, 250);
    }
  }

  function text(g, words, x, y, size, color) {
    g.font = 'bold ' + Math.round(size) + 'px Arial, Helvetica, sans-serif';
    g.textAlign = 'center';
    g.textBaseline = 'middle';
    g.fillStyle = color;
    g.fillText(words, x, y);
  }

  function line(g, x1, y1, x2, y2, color, thickness) {
    g.strokeStyle = color;
    g.lineWidth = thickness;
    g.beginPath();
    g.moveTo(x1, y1);
    g.lineTo(x2, y2);
    g.stroke();
  }

  function slide(g) {
    var picture = state.slide;
    if (!picture || !picture.width) { return; }
    var scale = Math.min(boardWidth / picture.width, boardHeight / picture.height);
    var w = picture.width * scale;
    var h = picture.height * scale;
    g.drawImage(picture, left + (boardWidth - w) / 2, top + (boardHeight - h) / 2, w, h);
  }

  /* Covers the page below the point the teacher has revealed. */
  function shade(g) {
    if (state.reveal === null) { return; }
    g.fillStyle = '#0D2B45';
    g.fillRect(left, top + state.reveal * boardHeight, boardWidth, (1 - state.reveal) * boardHeight);
  }

  /* Darkens everything except a circle. */
  function spotlight(g) {
    if (!state.spot) { return; }
    g.fillStyle = 'rgba(0, 0, 0, 0.86)';
    g.beginPath();
    g.rect(0, 0, width, height);
    /* Drawn the other way round, so it makes a hole. */
    g.arc(left + state.spot.x * boardWidth, top + state.spot.y * boardHeight, boardWidth / 7, 0, Math.PI * 2, true);
    g.fill();
  }

  function paper(g) {
    g.fillStyle = '#fff';
    g.fillRect(left, top, boardWidth, boardHeight);
    if (state.paper === 'grid') {
      squares(g, 16, 0);
    } else if (state.paper === 'graph') {
      squares(g, 48, 4);
    } else if (state.paper === 'lines') {
      for (var i = 1; i <= 8; i++) {
        var y = top + boardHeight * i / 9;
        line(g, left, y, left + boardWidth, y, '#96B4D7', boardWidth / 800);
      }
    }
  }

  /* "across" squares over the width; every "boldEvery"th line darker, if not zero. */
  function squares(g, across, boldEvery) {
    var size = boardWidth / across;
    var i;
    function bold(n) { return boldEvery && n % boldEvery === 0; }
    for (i = 1; i < across; i++) {
      line(g, left + size * i, top, left + size * i, top + boardHeight,
        bold(i) ? '#8CAF96' : '#C8D7E1', boardWidth / (bold(i) ? 800 : 1400));
    }
    for (i = 1; size * i < boardHeight; i++) {
      line(g, left, top + size * i, left + boardWidth, top + size * i,
        bold(i) ? '#8CAF96' : '#C8D7E1', boardWidth / (bold(i) ? 800 : 1400));
    }
  }

  function strokes(g) {
    var pen = ink.getContext('2d');
    pen.clearRect(0, 0, width, height);
    pen.lineCap = 'round';
    pen.lineJoin = 'round';
    for (var s = 0; s < state.strokes.length; s++) {
      var stroke = state.strokes[s];
      var p = stroke.points;
      if (p.length < 2) { continue; }
      pen.globalCompositeOperation = stroke.tool === 'erase' ? 'destination-out' : 'source-over';
      pen.globalAlpha = stroke.tool === 'mark' ? 0.4 : 1;
      pen.strokeStyle = stroke.color;
      pen.lineWidth = boardWidth * (stroke.tool === 'mark' ? 0.025 : stroke.tool === 'erase' ? 0.04 : 0.005);
      pen.beginPath();
      pen.moveTo(left + p[0] * boardWidth, top + p[1] * boardHeight);
      /* A single touch is a dot. */
      if (p.length === 2) { pen.lineTo(left + p[0] * boardWidth + 0.1, top + p[1] * boardHeight); }
      for (var i = 2; i < p.length - 1; i += 2) {
        pen.lineTo(left + p[i] * boardWidth, top + p[i + 1] * boardHeight);
      }
      pen.stroke();
    }
    pen.globalCompositeOperation = 'source-over';
    pen.globalAlpha = 1;
    g.drawImage(ink, 0, 0);
  }

  function dot(g, x, y, radius, color) {
    g.fillStyle = color;
    g.beginPath();
    g.arc(x, y, radius, 0, Math.PI * 2);
    g.fill();
  }

  function laser(g) {
    if (!state.laser) { return; }
    var x = left + state.laser.x * boardWidth;
    var y = top + state.laser.y * boardHeight;
    dot(g, x, y, boardWidth / 45, 'rgba(255, 30, 30, 0.3)');
    dot(g, x, y, boardWidth / 110, '#FF1E1E');
  }

  function timer(g) {
    var t = state.timer;
    var passed = Math.floor((new Date().getTime() - t.since) / 1000);
    var value = t.mode === 'down' ? Math.max(0, t.seconds - passed) : t.seconds + passed;
    var label = Math.floor(value / 60) + ':' + (value % 60 < 10 ? '0' : '') + (value % 60);
    var size = boardWidth / 14;
    g.font = 'bold ' + Math.round(size) + 'px Arial, Helvetica, sans-serif';
    var boxWidth = g.measureText(label).width + size * 2 / 3;
    var x = left + boardWidth - boxWidth - boardWidth / 60;
    var y = top + boardWidth / 60;
    var ending = t.mode === 'down' && value <= 60;
    g.fillStyle = ending ? (value <= 10 ? '#C81E1E' : '#FFB300') : 'rgba(13, 43, 69, 0.85)';
    g.fillRect(x, y, boxWidth, size * 1.35);
    text(g, label, x + boxWidth / 2, y + size * 0.72, size, ending && value > 10 ? '#000' : '#fff');
  }

  function reset() {
    state = fresh();
    render();
  }

  window.addEventListener('resize', soon);
  reset();
  return { apply: apply, reset: reset };
}
