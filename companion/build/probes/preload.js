(() => {
  contextBridge.exposeInMainWorld("companionProbe", { loaded: true });
})();
