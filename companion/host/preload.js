(() => {
  contextBridge.exposeInMainWorld("companionPlugins", {
    snapshot: () => ipcRenderer.invoke("companion-plugins:snapshot"),
    setEnabled: enabled => ipcRenderer.invoke("companion-plugins:set-enabled", enabled),
    onChange(listener) {
      const notify = (_event, snapshot) => listener(snapshot);
      ipcRenderer.on("companion-plugins:changed", notify);
      return () => ipcRenderer.removeListener("companion-plugins:changed", notify);
    },
  });
})();
