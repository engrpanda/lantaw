'use strict';
// The only things the page may ask the app to do.
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('lantaw', {
  onState: (callback) => ipcRenderer.on('state', (_event, state) => callback(state)),
  onSignal: (callback) => ipcRenderer.on('signal', (_event, message) => callback(message)),
  onEnd: (callback) => ipcRenderer.on('end', () => callback()),
  sendSignal: (message) => ipcRenderer.send('signal', message),
  disconnect: () => ipcRenderer.send('disconnect'),
  fullscreen: (on) => ipcRenderer.send('fullscreen', on),
  onTop: (on) => ipcRenderer.send('on-top', on),
  autostart: (on) => ipcRenderer.invoke('autostart', on),
  onUpdate: (callback) => ipcRenderer.on('update', (_event, version) => callback(version)),
  updateNow: () => ipcRenderer.send('update-now'),
});
