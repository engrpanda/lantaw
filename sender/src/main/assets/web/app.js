/*
 * Lantaw browser receiver.
 * Old TV browsers run this, so it must stay ES5: no let, const, arrows or classes.
 *
 * It tries the best way to show the phone first and steps down if that fails:
 *   smooth (WebRTC) -> compatible (Media Source video) -> basic (pictures).
 * Adding ?mode=compatible or ?mode=basic to the address starts lower down.
 */
(function () {
  'use strict';

  var START_TIMEOUT_MS = 15000;
  var MAX_RETRIES = 5;
  var LABELS = { smooth: 'Best (smooth)', compatible: 'Compatible', basic: 'Basic (slight delay)' };

  var Peer = window.RTCPeerConnection || window.webkitRTCPeerConnection || window.mozRTCPeerConnection;
  var Source = window.MediaSource || window.WebKitMediaSource;

  var form = document.getElementById('form');
  var codeBox = document.getElementById('code');
  var message = document.getElementById('message');
  var video = document.getElementById('video');
  var label = document.getElementById('label');
  var board = window.LantawBoard(document.getElementById('board'));

  var modes = [];
  if (window.WebSocket) {
    if (Peer) { modes.push('smooth'); }
    if (Source && Source.isTypeSupported && Source.isTypeSupported('video/mp4; codecs="avc1.42E01E"')) {
      modes.push('compatible');
    }
  }
  modes.push('basic');

  var wanted = /[?&]mode=([a-z]+)/.exec(window.location.search);
  if (wanted) {
    while (modes.length > 1 && modes[0] !== wanted[1]) { modes.shift(); }
  }

  document.getElementById('check').appendChild(
    document.createTextNode('This screen can use: ' + LABELS[modes[0]])
  );

  var token = '';
  var code = '';
  var modeIndex = 0;
  var socket = null;
  var peer = null;
  var media = null;
  var buffer = null;
  var queue = [];
  var startTimer = null;
  var playing = false;
  var retries = 0;
  var soundBlocked = false;

  form.onsubmit = function () {
    code = codeBox.value.replace(/\D/g, '');
    if (code.length !== 4) {
      say('Type all 4 numbers.');
      return false;
    }
    token = '';
    modeIndex = 0;
    retries = 0;
    if (modes[0] === 'basic') {
      return true; /* let the form load the picture page */
    }
    say('Connecting...');
    connect();
    return false;
  };

  function say(text) {
    message.innerHTML = '';
    message.appendChild(document.createTextNode(text));
  }

  function connect() {
    var mode = modes[modeIndex];
    cleanUp();
    if (mode === 'basic') {
      window.location.href = '/basic?' + (token ? 's=' + token : 'code=' + code);
      return;
    }
    var ws = new WebSocket('ws://' + window.location.hostname + ':' + LANTAW_WS_PORT);
    socket = ws;
    ws.binaryType = 'arraybuffer';
    ws.onopen = function () {
      var hello = { type: 'hello', mode: mode };
      if (token) { hello.token = token; } else { hello.code = code; }
      ws.send(JSON.stringify(hello));
    };
    ws.onmessage = function (event) {
      if (socket !== ws) { return; }
      if (typeof event.data !== 'string') {
        queue.push(event.data);
        feed();
        return;
      }
      handle(JSON.parse(event.data));
    };
    ws.onclose = function () {
      if (socket !== ws) { return; }
      lost();
    };
    startTimer = setTimeout(nextMode, START_TIMEOUT_MS);
  }

  function handle(data) {
    if (data.type === 'welcome') {
      token = data.token;
    } else if (data.type === 'rejected') {
      showStart(data.reason === 'busy' ? 'Another screen is already connected.' :
        data.reason === 'locked' ? 'Too many tries. Wait half a minute, then use the new code.' :
        'That code did not match. Check your phone and try again.');
    } else if (data.type === 'offer') {
      answer(data.sdp);
    } else if (data.type === 'ice' && peer) {
      peer.addIceCandidate(new window.RTCIceCandidate({
        sdpMid: data.sdpMid, sdpMLineIndex: data.sdpMLineIndex, candidate: data.candidate
      }), ignore, ignore);
    } else if (data.type === 'board') {
      board.apply(data);
    } else if (data.type === 'video') {
      startVideo(data.codec);
    } else if (data.type === 'bye') {
      showStart('Stopped on the phone.');
    }
  }

  /* ---- smooth: WebRTC ---- */

  function answer(sdp) {
    var pc = new Peer({ iceServers: [] });
    peer = pc;
    pc.onicecandidate = function (event) {
      var c = event.candidate;
      if (c && peer === pc) {
        socket.send(JSON.stringify({
          type: 'ice', sdpMid: c.sdpMid, sdpMLineIndex: c.sdpMLineIndex, candidate: c.candidate
        }));
      }
    };
    if ('ontrack' in pc) {
      pc.ontrack = function (event) {
        attach(event.streams && event.streams[0] ? event.streams[0] : new window.MediaStream([event.track]));
      };
    } else {
      pc.onaddstream = function (event) { attach(event.stream); };
    }
    pc.oniceconnectionstatechange = function () {
      if (peer === pc && pc.iceConnectionState === 'failed') {
        if (playing) { lost(); } else { nextMode(); }
      }
    };
    /* The callback style works on both old and new browsers. */
    pc.setRemoteDescription(new window.RTCSessionDescription({ type: 'offer', sdp: sdp }), function () {
      pc.createAnswer(function (description) {
        pc.setLocalDescription(description, function () {
          socket.send(JSON.stringify({ type: 'answer', sdp: description.sdp }));
        }, nextMode);
      }, nextMode);
    }, nextMode);
  }

  function attach(stream) {
    /* Called once for the picture and once for the sound, with the same stream. */
    if (video.srcObject === stream) { return; }
    showViewer();
    video.muted = false;
    if ('srcObject' in video) {
      video.srcObject = stream;
    } else {
      video.src = window.URL.createObjectURL(stream);
    }
    play();
  }

  /* ---- compatible: Media Source ---- */

  function startVideo(codec) {
    var type = 'video/mp4; codecs="' + codec + '"';
    if (!Source.isTypeSupported(type)) {
      nextMode();
      return;
    }
    var source = new Source();
    media = source;
    buffer = null;
    queue = [];
    showViewer();
    source.addEventListener('sourceopen', function () {
      if (media !== source || buffer) { return; }
      try {
        buffer = source.addSourceBuffer(type);
      } catch (e) {
        nextMode();
        return;
      }
      buffer.addEventListener('updateend', feed);
      feed();
    });
    video.src = window.URL.createObjectURL(source);
    play();
  }

  function feed() {
    if (!buffer || buffer.updating) { return; }
    var ranges = buffer.buffered;
    if (ranges.length) {
      var end = ranges.end(ranges.length - 1);
      /* Stay close to live: jump forward if we have fallen behind. */
      if (end - video.currentTime > 1 || video.currentTime < ranges.start(0)) {
        video.currentTime = Math.max(ranges.start(0), end - 0.1);
      }
      if (end - ranges.start(0) > 30) {
        buffer.remove(ranges.start(0), end - 10);
        return;
      }
    }
    if (queue.length) {
      try {
        buffer.appendBuffer(queue.shift());
      } catch (e) {
        nextMode();
      }
      if (video.paused) { play(); }
    }
  }

  /* ---- shared ---- */

  video.addEventListener('playing', function () {
    playing = true;
    retries = 0;
    clearTimeout(startTimer);
  });

  function play() {
    var result = video.play();
    if (result && result['catch']) {
      result['catch'](function (error) {
        /* Some browsers only allow sound after a button press: show the picture meanwhile. */
        if (error && error.name === 'NotAllowedError' && !video.muted) {
          video.muted = true;
          soundBlocked = true;
          label.innerHTML = '';
          label.appendChild(document.createTextNode('Press OK for sound'));
          play();
        }
      });
    }
  }

  function showViewer() {
    document.getElementById('start').style.display = 'none';
    document.getElementById('viewer').style.display = 'block';
    label.innerHTML = '';
    label.appendChild(document.createTextNode(LABELS[modes[modeIndex]] + ' - press OK for full screen'));
    setTimeout(function () { label.innerHTML = ''; }, 5000);
  }

  function showStart(text) {
    cleanUp();
    token = '';
    document.getElementById('viewer').style.display = 'none';
    document.getElementById('start').style.display = 'block';
    say(text);
    codeBox.value = '';
    codeBox.focus();
  }

  function nextMode() {
    if (modeIndex < modes.length - 1) {
      modeIndex++;
      connect();
    }
  }

  /* The connection dropped: come back the same way, a few times. */
  function lost() {
    if (!token) {
      showStart('Could not reach your phone. Check both are on the same Wi-Fi.');
    } else if (retries < MAX_RETRIES) {
      retries++;
      cleanUp();
      setTimeout(connect, 2000);
    } else {
      showStart('Connection lost. Type the code on your phone to try again.');
    }
  }

  function cleanUp() {
    stopRecording();
    clearTimeout(startTimer);
    playing = false;
    if (socket) {
      var old = socket;
      socket = null;
      old.close();
    }
    if (peer) {
      peer.close();
      peer = null;
    }
    media = null;
    buffer = null;
    queue = [];
    board.reset();
    soundBlocked = false;
    video.muted = true;
    detach();
  }

  /* A stream left on the video element would hide whatever we try next. */
  function detach() {
    if (video.srcObject) { video.srcObject = null; }
    if (video.getAttribute('src')) {
      video.removeAttribute('src');
      video.load();
    }
  }

  function fullScreen() {
    if (soundBlocked) {
      soundBlocked = false;
      video.muted = false;
      label.innerHTML = '';
    }
    var page = document.getElementById('viewer');
    var request = page.requestFullscreen || page.webkitRequestFullscreen ||
      page.mozRequestFullScreen || page.msRequestFullscreen;
    if (request) { request.call(page); }
  }

  document.getElementById('viewer').onclick = fullScreen;
  document.onkeydown = function (event) {
    if ((event || window.event).keyCode === 13 &&
        document.getElementById('viewer').style.display === 'block') {
      fullScreen();
    }
  };

  /* ---- tools for laptops: they need a mouse, so TVs rarely see them ---- */

  var tools = document.getElementById('tools');
  var recordButton = document.getElementById('record');
  var recorder = null;
  var hideTimer = null;

  function offer(id, supported, action) {
    var button = document.getElementById(id);
    if (!supported) { return; }
    button.style.display = 'inline-block';
    button.onclick = function (event) {
      event.stopPropagation(); /* a click elsewhere means full screen */
      action();
    };
  }

  var page = document.getElementById('viewer');
  offer('full', !!(page.requestFullscreen || page.webkitRequestFullscreen ||
    page.mozRequestFullScreen || page.msRequestFullscreen), fullScreen);
  offer('float', !!(document.pictureInPictureEnabled && video.requestPictureInPicture), floatWindow);
  offer('photo', 'download' in document.createElement('a') && !!document.createElement('canvas').getContext, takePhoto);
  offer('record', !!(window.MediaRecorder && (video.captureStream || video.mozCaptureStream)), toggleRecording);

  document.getElementById('viewer').onmousemove = function () {
    tools.style.display = 'block';
    clearTimeout(hideTimer);
    hideTimer = setTimeout(function () {
      /* Stay visible while recording, so it can be stopped. */
      if (!recorder) { tools.style.display = 'none'; }
    }, 3000);
  };

  function floatWindow() {
    var result = document.pictureInPictureElement ?
      document.exitPictureInPicture() : video.requestPictureInPicture();
    if (result && result['catch']) { result['catch'](ignore); }
  }

  function takePhoto() {
    if (!video.videoWidth) { return; }
    var canvas = document.createElement('canvas');
    canvas.width = video.videoWidth;
    canvas.height = video.videoHeight;
    canvas.getContext('2d').drawImage(video, 0, 0);
    download(canvas.toDataURL('image/png'), 'png');
  }

  function toggleRecording() {
    if (recorder) {
      stopRecording();
      return;
    }
    var chunks = [];
    var next;
    try {
      next = new window.MediaRecorder(video.captureStream ? video.captureStream() : video.mozCaptureStream());
      next.ondataavailable = function (event) {
        if (event.data && event.data.size) { chunks.push(event.data); }
      };
      next.onstop = function () {
        if (recorder === next) { stopRecording(); }
        if (chunks.length) {
          var type = chunks[0].type || 'video/webm';
          var url = window.URL.createObjectURL(new window.Blob(chunks, { type: type }));
          download(url, type.indexOf('mp4') >= 0 ? 'mp4' : 'webm');
        }
      };
      next.start(1000);
    } catch (e) {
      recordButton.style.display = 'none';
      return;
    }
    recorder = next;
    recordButton.innerHTML = 'Stop recording';
  }

  /* Saves what was recorded so far, also when the connection ends. */
  function stopRecording() {
    var current = recorder;
    if (!current) { return; }
    recorder = null;
    recordButton.innerHTML = 'Record';
    if (current.state !== 'inactive') { current.stop(); }
  }

  function download(url, extension) {
    var link = document.createElement('a');
    link.href = url;
    link.download = 'lantaw-' + new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-') + '.' + extension;
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
  }

  function ignore() {}

  codeBox.focus();
}());
