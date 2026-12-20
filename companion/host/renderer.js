"use strict";

(() => {
  const manager = "companion-plugins";
  const android = "companion-android";
  const errorCodes = new Set(["INVALID_PLUGIN", "START_FAILED", "START_TIMEOUT", "PROCESS_EXIT", "PROTOCOL_ERROR", "HEARTBEAT_TIMEOUT", "REVOCATION_IPC_FAILED"]);
  const revocationFailure = {
    zh: "撤权通信失败，插件已停止，所有手机暂时断开。恢复后请重新核对权限。",
    en: "Revocation could not be delivered. The plugin stopped and all phones disconnected. Check permissions after recovery.",
    ja: "権限解除の通信に失敗し、プラグインが停止して全端末が切断されました。復旧後に権限を確認してください。",
    ko: "권한 취소 전송 실패로 플러그인이 중지되고 모든 휴대폰의 연결이 끊겼습니다. 복구 후 권한을 확인하세요.",
    es: "No se pudo enviar la revocación. Se detuvo el complemento y se desconectaron todos los móviles. Revisa los permisos al recuperar la conexión.",
  };
  const copy = {
    en: {
      plugins: "Plugins", android: "Android Companion", builtin: "Built-in",
      disabled: "Off", starting: "Starting…", running: "Running", error: "Plugin stopped unexpectedly",
      unavailable: "Could not confirm plugin status.", retry: "Retry", open: "Open", manage: "Manage",
      temporary: "Enabling lasts until you quit Clawd.",
      devices: "No devices connected", offline: "Enable local networking in Android Companion to pair.",
    },
    zh: {
      plugins: "插件管理", android: "Android 伴侣", builtin: "内置",
      disabled: "已关闭", starting: "正在启动…", running: "运行中", error: "插件异常停止",
      unavailable: "无法确认插件状态。", retry: "重试", open: "打开", manage: "管理插件",
      temporary: "仅本次运行有效，退出 Clawd 后会自动关闭。",
      devices: "未连接设备", offline: "在 Android 伴侣页开启局域网后即可扫码配对。",
    },
    ja: {
      plugins: "プラグイン", android: "Android コンパニオン", builtin: "組み込み",
      disabled: "オフ", starting: "起動中…", running: "実行中", error: "プラグインが異常停止しました",
      unavailable: "状態を確認できません。", retry: "再試行", open: "開く", manage: "管理",
      temporary: "Clawd を終了すると自動的にオフになります。",
      devices: "接続中の端末はありません", offline: "ローカルネットワークでペアリングできます。",
    },
    ko: {
      plugins: "플러그인", android: "Android 도우미", builtin: "기본 제공",
      disabled: "꺼짐", starting: "시작 중…", running: "실행 중", error: "플러그인이 예기치 않게 중지됨",
      unavailable: "상태를 확인할 수 없습니다.", retry: "다시 시도", open: "열기", manage: "관리",
      temporary: "Clawd를 종료하면 자동으로 꺼집니다.",
      devices: "연결된 기기 없음", offline: "로컬 네트워크에서 연결하세요.",
    },
    es: {
      plugins: "Complementos", android: "Asistente Android", builtin: "Integrado",
      disabled: "Desactivado", starting: "Iniciando…", running: "Activo", error: "El complemento se detuvo inesperadamente",
      unavailable: "No se pudo confirmar el estado.", retry: "Reintentar", open: "Abrir", manage: "Gestionar",
      temporary: "Se desactiva al salir de Clawd.",
      devices: "Sin dispositivos conectados", offline: "Activa la red local para vincular el móvil.",
    },
  };

  function init(core, sidebar) {
    const bridge = window.companionPlugins;
    if (!bridge || !["snapshot", "setEnabled", "onChange"].every(key => typeof bridge[key] === "function")
        || core.tabs[manager]) return;
    const { buildButton, buildSettingRow, buildSection, buildSwitch } = core.helpers;
    for (const [lang, dict] of Object.entries(core.i18n.STRINGS)) {
      const text = copy[lang] || copy.en;
      dict.companionPlugins = text.plugins;
      dict.companionAndroid = text.android;
    }
    const icons = globalThis.ClawdSettingsIcons?.ICONS;
    if (icons) {
      const icon = path => '<svg viewBox="0 0 24 24" width="100%" height="100%" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"><path d="' + path + '"/></svg>';
      icons[manager] = icon("M8 3v5m8-5v5M5 8h14v3a7 7 0 0 1-14 0zM12 18v3");
      icons[android] = icon("M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM11 19h2");
    }

    let current = null;
    let unavailable = false;
    let pending = false;
    let disposed = false;
    const running = () => current?.enabled && current.status === "running";
    function refresh() {
      if (disposed) return;
      const index = sidebar.findIndex(tab => tab.id === android);
      const changed = Boolean(running()) !== (index !== -1);
      if (changed && running()) {
        core.tabs[android] = { render };
        sidebar.push({ id: android, labelKey: "companionAndroid", available: true });
      } else if (changed) {
        sidebar.splice(index, 1);
        delete core.tabs[android];
        if (core.state.activeTab === android) {
          core.ops.selectTab(manager);
          document.getElementById("settings-navigation-" + manager + "-tab")?.focus();
          return;
        }
      }
      const active = [manager, android].includes(core.state.activeTab);
      if (changed || active) core.ops.requestRender({ sidebar: changed, content: active, preserveScroll: true });
    }

    function accept(snapshot) {
      if (!snapshot || !Number.isSafeInteger(snapshot.revision) || snapshot.revision < 0
          || typeof snapshot.enabled !== "boolean" || typeof snapshot.version !== "string"
          || !["disabled", "starting", "running", "error"].includes(snapshot.status)) {
        unavailable = true;
      } else if (!current || snapshot.revision >= current.revision) {
        current = snapshot;
        unavailable = false;
      }
    }

    async function request(enabled) {
      if (pending || disposed) return;
      const previous = current;
      pending = true;
      refresh();
      try {
        const result = await (enabled === undefined ? bridge.snapshot() : bridge.setEnabled(enabled));
        accept(result);
      } catch {
        if (previous === current) unavailable = true;
      } finally {
        pending = false;
        refresh();
      }
    }

    function render(panel) {
      const text = copy[core.state.snapshot?.lang] || copy.en;
      const detail = core.state.activeTab === android;
      const failed = current?.status === "error";
      const status = unavailable ? text.unavailable : failed && current.error === "REVOCATION_IPC_FAILED"
        ? revocationFailure[core.state.snapshot?.lang] || revocationFailure.en
        : text[current?.status] || "…";
      const error = !unavailable && failed && errorCodes.has(current.error) ? " · " + current.error : "";
      const version = current?.version ? " · v" + current.version : "";
      const row = buildSettingRow({
        label: text.android, description: text.builtin + version + " · " + status + error,
      });
      row.descriptionElement.setAttribute("role", failed || unavailable ? "alert" : "status");
      const button = (label, onClick) => buildButton({ label, onClick, pending });
      const control = unavailable || failed
        ? button(text.retry, () => request(unavailable ? undefined : true))
        : buildSwitch({
          checked: Boolean(current?.enabled), pending: pending || current?.status === "starting",
          disabled: !current, ariaLabelledBy: row.labelElement.id, ariaDescribedBy: row.descriptionElement.id,
          onToggle: ({ nextChecked }) => request(nextChecked),
        }).element;
      control.setAttribute("data-settings-focus-key", "companion-toggle");
      row.controlElement.appendChild(control);
      const info = buildSettingRow({
        label: detail && !current?.lan?.devices?.length ? text.devices : text.temporary, description: text.offline,
      });
      if (running()) {
        const target = detail ? manager : android;
        info.controlElement.appendChild(button(detail ? text.manage : text.open, () => {
          core.ops.selectTab(target);
          document.getElementById("settings-navigation-" + target + "-tab")?.focus();
        }));
      }
      panel.appendChild(buildSection(detail ? text.android : text.plugins, [row.element, info.element]));
      if (!detail && typeof bridge.previewManifest === "function") {
        const zh = core.state.snapshot?.lang === "zh";
        const preview = buildSettingRow({
          label: zh ? "本地插件清单预览" : "Local plugin manifest preview",
          description: zh ? "查看声明的文本设置项。" : "Inspect declared text settings.",
        });
        const previewButton = button(zh ? "选择 JSON" : "Choose JSON", async () => {
          if (previewButton.disabled || disposed) return;
          previewButton.disabled = true;
          try { await bridge.previewManifest(); }
          catch {
            preview.descriptionElement.setAttribute("role", "alert");
            preview.descriptionElement.textContent = zh ? "无法打开预览。" : "Unable to open the preview.";
          } finally { previewButton.disabled = false; }
        });
        previewButton.setAttribute("data-settings-focus-key", "companion-preview-manifest");
        preview.controlElement.appendChild(previewButton);
        panel.appendChild(buildSection(zh ? "插件预览" : "Plugin preview", [preview.element]));
      }
      if (detail && running() && bridge.android) {
        globalThis.renderCompanionLan(panel, core, current, async command => {
          try { accept(await bridge.android(command)); }
          catch { unavailable = true; }
          refresh();
        });
      }
    }

    core.tabs[manager] = { render };
    sidebar.push({ id: manager, labelKey: "companionPlugins", available: true, groupStart: true });
    const unsubscribe = bridge.onChange(snapshot => {
      if (disposed) return;
      accept(snapshot);
      refresh();
    });
    window.addEventListener("beforeunload", () => {
      disposed = true;
      unsubscribe();
    }, { once: true });
    void request();
  }

  globalThis.CompanionSettings = { init };
})();
