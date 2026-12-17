"use strict";

(() => {
  const labels = {
    zh: ["局域网", "选择与手机同网的地址。仅在开启后监听。", "开启", "关闭", "生成配对码", "重新生成",
      "在手机的设备页扫码，核对电脑名及 SHA-256 指纹。二维码仅可使用一次，2 分钟内有效。请勿分享。",
      "没有可用的私网 IPv4，请连接 Wi-Fi 后重试。", "操作未完成，请检查地址、端口 39847 和设备状态。",
      "在线", "离线", "分享会话摘要", "停止分享", "撤销配对", "核对手机上的配对编号。仅分享 Agent、项目名、会话编号和更新时间。手机无法发送或审批。", "确认撤销"],
    en: ["Local network", "Select the address on your phone’s network. Listening starts only when enabled.", "Start", "Stop", "Pair phone", "New code",
      "Scan from Devices and compare the computer name and SHA-256 fingerprint. Single use, expires in 2 minutes. Keep private.",
      "Connect to a private IPv4 network and try again.", "Check the address, port 39847 and device status.",
      "Online", "Offline", "Share session summaries", "Stop sharing", "Unpair", "Match the code on your phone. Only agent, project name, session code and update time. No sending or approvals.", "Confirm removal"],
    ja: ["ローカルネットワーク","スマホと同じネットワークのアドレスを選択。","開始","停止","ペアリング","再発行","端末でスキャンして名前と SHA-256 を照合。2 分間、1 回限り。共有禁止。","プライベート IPv4 に接続してください。","アドレス、ポート 39847 と端末を確認してください。","オンライン","オフライン","概要を共有","共有停止","解除","エージェント、プロジェクト名、識別子、更新日時のみ。送信と承認は不可。","解除を確定"],
    ko: ["로컬 네트워크","휴대폰과 같은 네트워크의 주소를 선택하세요.","시작","중지","휴대폰 연결","새 코드","스캔 후 이름과 SHA-256을 확인하세요. 2분간 1회용이며 공유하지 마세요.","사설 IPv4에 연결하세요.","주소, 포트 39847 및 기기를 확인하세요.","온라인","오프라인","세션 요약 공유","공유 중지","연결 해제","에이전트, 프로젝트 이름, 세션 번호 및 갱신 시간만 공유합니다. 전송과 승인은 불가능합니다.","해제 확인"],
    es: ["Red local","Elige la dirección de la red del móvil.","Iniciar","Detener","Vincular móvil","Nuevo código","Escanea y verifica el nombre y la huella SHA-256. Un solo uso durante 2 minutos. No compartir.","Conéctate a una red IPv4 privada.","Comprueba la dirección, el puerto 39847 y el dispositivo.","En línea","Sin conexión","Compartir resumen","Dejar de compartir","Desvincular","Solo agente, proyecto, identificador y hora. Sin envíos ni aprobaciones.","Confirmar retirada"],
  };
  const activityLabels = {
    zh: ["工作状态", "分享状态", "停止状态共享", "包括运行、完成、中断及最近提示，不含请求内容。"],
    en: ["Activity", "Share activity", "Stop sharing activity", "Running, done, interrupted and recent alerts. No request contents."],
    ja: ["作業状況", "状況を共有", "共有停止", "進行、完了、中断、最近の通知のみ。"],
    ko: ["작업 상태", "상태 공유", "상태 공유 중지", "진행, 완료, 중단 및 최근 알림만 공유합니다."],
    es: ["Actividad", "Compartir actividad", "Dejar de compartir actividad", "Solo progreso, finalización, interrupciones y avisos recientes."],
  };
  const replyLabels = {
    zh: ["选择最近回复", "收起会话", "预览并确认", "停止分享回复", "仅分享确认的这条内容，最多五分钟。"],
    en: ["Choose reply", "Hide sessions", "Review reply", "Remove reply", "Only the confirmed reply, for up to five minutes."],
    ja: ["返信を選択", "閉じる", "内容を確認", "共有を終了", "確認した返信のみ最大 5 分間。"],
    ko: ["답변 선택", "닫기", "내용 확인", "공유 중지", "확인한 답변만 최대 5분간 공유됩니다."],
    es: ["Elegir respuesta", "Cerrar", "Revisar", "Retirar", "Solo la respuesta confirmada durante cinco minutos."],
  };
  let choosing;
  let confirmId;
  globalThis.renderCompanionLan = (panel, core, state, act) => {
    const [network, help, start, stop, invite, renew, instructions, absent, error, online,
      offline, share, unshare, forget, scope, confirm] = labels[core.state.snapshot?.lang] || labels.en;
    const { buildButton, buildSettingRow, buildSection } = core.helpers;
    const rows = [];
    const lan = state.lan;
    function row(label, description) {
      const item = buildSettingRow({ label, description });
      rows.push(item.element);
      return item;
    }
    function button(item, label, key, onClick) {
      const btn = buildButton({ label, onClick });
      btn.setAttribute("data-settings-focus-key", "lan-" + key);
      item.controlElement.appendChild(btn);
    }
    if (state.failed) row(network, error).descriptionElement.setAttribute("role", "alert");
    if (!lan?.running) {
      if (!state.hosts?.length) row(network, absent);
      for (const host of state.hosts || []) {
        button(row(host, help), start, "start-" + host, () => act({ op: "start", host }));
      }
    } else {
      button(row(lan.name, lan.host + ":" + lan.port), stop, "stop", () => act({ op: "stop" }));
      const pairing = row(invite, instructions);
      button(pairing, lan.invite ? renew : invite, "invite", () => act({ op: "invite" }));
      if (lan.invite) {
        const image = document.createElement("img");
        image.src = lan.invite.qr;
        image.alt = invite;
        image.style.cssText = "display:block;width:270px;max-width:100%;margin:12px auto;image-rendering:pixelated";
        const code = document.createElement("div");
        code.textContent = "SHA-256 · " + lan.pin;
        code.style.cssText = "font:12px/1.6 monospace;overflow-wrap:anywhere;text-align:center;padding:0 14px 14px";
        const box = document.createElement("div");
        box.append(image, code);
        rows.push(box);
      }
    }
    for (const device of lan?.devices || []) {
      const active = lan.running && device.online;
      const item = row(device.name + " · " + device.code + " · " + (active ? online : offline), scope);
      const id = device.id;
      if (lan.running) button(item, device.allowed ? unshare : share, "grant-" + id,
        () => act({ op: "grant", id, allowed: !device.allowed }));
      if (lan.running && device.allowed) {
        const [title, enable, disable, description] = activityLabels[core.state.snapshot?.lang] || activityLabels.en;
        button(row(title + " · " + device.code, description), device.activity ? disable : enable,
          "activity-" + id, () => act({ op: "activity", id, allowed: !device.activity }));
      }
      if (lan.running && device.online && device.allowed && (state.choices?.length || device.replySessionId)) {
        const [choose, hide, review, clear, note] = replyLabels[core.state.snapshot?.lang] || replyLabels.en;
        const reply = row(choose + " · " + device.code, note);
        if (device.replySessionId) {
          button(reply, clear, "clear-" + id, () => act({ op: "clearReply", id }));
        } else {
          button(reply, choosing === id ? hide : choose, "choose-" + id, () => {
            choosing = choosing === id ? null : id;
            core.ops.requestRender({ content: true, preserveScroll: true });
          });
          if (choosing === id) for (const choice of state.choices) {
            button(row(choice.project, choice.title), review, "review-" + id + "-" + choice.id, () => {
              choosing = null;
              act({ op: "reviewReply", id, sessionId: choice.id });
            });
          }
        }
      }
      const armed = confirmId === id;
      button(item, armed ? confirm : forget, "revoke-" + id, () => {
        confirmId = armed ? null : id;
        if (armed) act({ op: "revoke", id });
        else core.ops.requestRender({ content: true, preserveScroll: true });
      });
    }
    panel.appendChild(buildSection(network, rows));
  };
})();
