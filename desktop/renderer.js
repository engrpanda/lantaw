'use strict';
const $ = (id) => document.getElementById(id);
const video = $('video');
const viewer = $('viewer');
const board = window.LantawBoard($('board'));

let peer = null;
let waiting = []; // network candidates that arrived before the offer

window.lantaw.onState((state) => {
  $('name').textContent = state.name;
  $('pin').textContent = state.pin;
  $('address').textContent = state.address ? `Address: ${state.address}` : '';
  $('qrPanel').hidden = !state.qr;
  if (state.qr) $('qr').src = state.qr;
  $('status').textContent = {
    waiting: 'Waiting for a phone...',
    connected: `Connecting to ${state.device}...`,
    reconnecting: 'Connection lost. Waiting for the phone...',
    'no-network': 'This computer is not on a network. Connect to Wi-Fi.',
  }[state.status];
});

window.lantaw.onSignal(async (message) => {
  if (message.type === 'board') {
    board.apply(message);
    return;
  }
  if (message.type === 'ice') {
    const candidate = { sdpMid: message.sdpMid, sdpMLineIndex: message.sdpMLineIndex, candidate: message.candidate };
    if (peer && peer.remoteDescription) peer.addIceCandidate(candidate).catch(() => {});
    else waiting.push(candidate);
    return;
  }
  if (message.type !== 'offer') return;
  if (peer) peer.close();
  // No servers in between: everything stays on the local network.
  const pc = new RTCPeerConnection({ iceServers: [] });
  peer = pc;
  pc.onicecandidate = ({ candidate }) => {
    if (candidate && peer === pc) {
      window.lantaw.sendSignal({
        type: 'ice', sdpMid: candidate.sdpMid, sdpMLineIndex: candidate.sdpMLineIndex, candidate: candidate.candidate,
      });
    }
  };
  pc.ontrack = (event) => {
    // Called once for the picture and once for the sound, with the same stream.
    const stream = event.streams[0] || new MediaStream([event.track]);
    if (video.srcObject !== stream) video.srcObject = stream;
  };
  pc.onconnectionstatechange = () => {
    if (peer === pc && pc.connectionState === 'failed') window.lantaw.disconnect();
  };
  try {
    await pc.setRemoteDescription({ type: 'offer', sdp: message.sdp });
    for (const candidate of waiting.splice(0)) pc.addIceCandidate(candidate).catch(() => {});
    await pc.setLocalDescription(await pc.createAnswer());
    window.lantaw.sendSignal({ type: 'answer', sdp: pc.localDescription.sdp });
  } catch (error) {
    console.error(error);
    window.lantaw.disconnect();
  }
});

// Switch to the picture only once there is one.
video.onplaying = () => {
  viewer.hidden = false;
  $('ready').hidden = true;
  window.dispatchEvent(new Event('resize'));
  showTools();
};

window.lantaw.onEnd(() => {
  if (peer) peer.close();
  peer = null;
  waiting = [];
  board.reset();
  video.srcObject = null;
  viewer.hidden = true;
  $('ready').hidden = false;
});

let hideTimer = null;
function showTools() {
  viewer.classList.remove('idle');
  clearTimeout(hideTimer);
  hideTimer = setTimeout(() => viewer.classList.add('idle'), 3000);
}
viewer.onmousemove = showTools;
video.ondblclick = () => window.lantaw.fullscreen();

let onTop = false;
function setOnTop(on) {
  onTop = on;
  $('onTop').checked = on;
  $('viewerTop').textContent = on ? 'Stop keeping on top' : 'Keep on top';
  window.lantaw.onTop(on);
}

$('full').onclick = () => window.lantaw.fullscreen();
$('viewerFull').onclick = () => window.lantaw.fullscreen();
$('viewerTop').onclick = () => setOnTop(!onTop);
$('onTop').onchange = () => setOnTop($('onTop').checked);
$('disconnect').onclick = () => window.lantaw.disconnect();

document.addEventListener('keydown', (event) => {
  if (event.key === 'F11') window.lantaw.fullscreen();
  if (event.key === 'Escape') window.lantaw.fullscreen(false);
});

// Shown only on the start screen, so it never interrupts a lesson.
window.lantaw.onUpdate((version) => {
  $('updateText').textContent = `Version ${version} is ready. It installs when you close Lantaw.`;
  $('update').hidden = false;
});
$('updateNow').onclick = () => window.lantaw.updateNow();

window.lantaw.autostart().then((enabled) => {
  if (enabled === null) return;
  $('autostartRow').hidden = false;
  $('autostart').checked = enabled;
  $('autostart').onchange = () => window.lantaw.autostart($('autostart').checked);
});
