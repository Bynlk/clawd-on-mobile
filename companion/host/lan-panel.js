"use strict";

(() => {
  const labels = {
    zh: ["局域网", "选择与手机同网的地址。仅在开启后监听。", "开启", "关闭", "生成配对码", "重新生成",
      "在手机的设备页扫码，核对电脑名及 SHA-256 指纹。二维码仅可使用一次，2 分钟内有效。请勿分享。",
      "没有可用的私网 IPv4，请连接 Wi-Fi 后重试。", "操作未完成，请检查地址、端口 39847 和设备状态。",
      "在线", "离线", "分享会话摘要", "停止分享", "撤销配对", "核对手机上的配对编号。摘要授权不包含发送或审批。", "确认撤销"],
    en: ["Local network", "Select the address on your phone’s network. Listening starts only when enabled.", "Start", "Stop", "Pair phone", "New code",
      "Scan from Devices and compare the computer name and SHA-256 fingerprint. Single use, expires in 2 minutes. Keep private.",
      "Connect to a private IPv4 network and try again.", "Check the address, port 39847 and device status.",
      "Online", "Offline", "Share session summaries", "Stop sharing", "Unpair", "Match the code on your phone. Summary access does not allow sending or approvals.", "Confirm removal"],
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
  const chatLabels = {
    zh: ["持续对话", "选择会话", "收起", "只读", "收发消息", "关闭对话", "仅授权所选会话。实时读取历史和新回复，发送取决于原会话能力。", "对话授权失败，请核实本地记录和终端状态，或改用只读。"],
    en: ["Live chat", "Select session", "Hide", "Read", "Read & send", "Disconnect", "Share history and updates for one session. Sending requires a verified route.", "Cannot authorize. Verify the transcript and terminal or try read-only."],
    ja: ["チャット", "選択", "閉じる", "閲覧", "送受信", "解除", "選択したセッションの履歴と更新を共有します。", "承認できません。閲覧のみをお試しください。"],
    ko: ["대화", "세션 선택", "닫기", "읽기", "송수신", "해제", "선택한 세션의 기록과 업데이트를 공유합니다.", "승인 실패. 읽기 전용으로 시도하세요."],
    es: ["Chat en vivo", "Elegir sesión", "Cerrar", "Leer", "Leer y enviar", "Desconectar", "Comparte el historial y las respuestas de la sesión elegida.", "No se pudo autorizar. Prueba solo lectura."],
  };
  const questionLabels = {
    zh: ["手机单选提问", "开始接收本机 Claude Code 的单选提问。每条都须指定手机并单独确认。退出后关闭。",
      "启用转发", "关闭转发", "分享给这部手机", "未分享，提问或接收设备可能已失效。"],
    en: ["Single-choice questions", "Collect supported questions from local Claude Code. Confirm each question and phone separately. Turns off on quit.",
      "Enable sharing", "Disable sharing", "Share to this phone", "Not shared. The question or receiving phone may be unavailable."],
  };
  const approvalLabels = {
    zh: ["手机读取审批", "每次分享前核对具体文件和接收手机。", "启用审批", "关闭审批", "交给此手机审批", "未分享审批。请核对电脑上的请求。"],
    en: ["Phone approval for file reads", "Review the file and receiving phone before sharing.", "Enable approvals",
      "Disable approvals", "Send to this phone", "Approval was not shared. Check the request on the computer."],
  };
  const relayLabels = {
    zh: ["自部署中继", "本次运行提供获准会话摘要。", "导入配置并启用", "停止中继", "本次运行提供获准摘要和匿名后台状态。", "可逐会话授权中继只读历史。"],
    en: ["Self-hosted relay", "Authorized summaries for this run.", "Import configuration and enable", "Stop relay",
      "Authorized summaries and anonymous background status for this run.", "You can grant read-only history through the relay for individual sessions."],
  };
  let chatDevice;
  let relayDevice;
  let choosing;
  let confirmId;
  let managedPrompt = "";
  let managedChoice;
  let managedForm;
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
      return btn;
    }
    const [chat, select, hideChat, read, write, disconnect, hint, chatError] =
      chatLabels[core.state.snapshot?.lang] || chatLabels.en;
    const [question, questionHint, enableQuestions, disableQuestions, shareQuestion, questionError] =
      questionLabels[core.state.snapshot?.lang] || questionLabels.en;
    const [approval, approvalHint, enableApprovals, disableApprovals, shareApproval, approvalError] =
      approvalLabels[core.state.snapshot?.lang] || approvalLabels.en;
    const managed = state.managedCodex;
    const managedQuestion = managed?.question;
    const zh = core.state.snapshot?.lang === "zh";
    if (!managedQuestion || managedForm?.id !== managedQuestion.id) managedForm = undefined;
    if (state.chatError) row(chat, chatError).descriptionElement.setAttribute("role", "alert");
    if (state.questionError) row(question, questionError).descriptionElement.setAttribute("role", "alert");
    if (state.approvalError) row(approval, approvalError).descriptionElement.setAttribute("role", "alert");
    if (lan?.running && managed) {
      const title = managed.allowCommands ? (zh ? "Codex 计划 · 命令需审批" : "Codex planning with command approvals")
        : (zh ? "Codex 只读计划" : "Codex read-only planning");
      const active = managed.state === "ready" || managed.state === "busy" || managed.state === "opening";
      const summary = managed.state === "failed" ? (zh ? "Codex 连接已结束。请检查所选程序和配置。" : "The Codex connection ended. Check the executable and profile.")
        : managed.state === "opening" ? (zh ? "正在连接 Codex…" : "Connecting to Codex…")
          : managed.state === "busy" ? (zh ? "正在处理本次计划。" : "Planning is in progress.")
            : (zh ? "用所选项目和配置开启新的只读线程。" : "Start a new read-only thread with the selected project and profile.");
      button(row(title, summary), active ? (zh ? "停止" : "Stop") : (zh ? "开启计划" : "Start planning"),
        "codex-start-stop", () => {
          if (active) { managedPrompt = ""; managedChoice = undefined; managedForm = undefined; }
          act({ op: active ? "managedCodexStop" : "managedCodexStart" });
        });
      if (managed.state === "ready") {
        const label = zh ? "计划任务" : "Planning task";
        const task = row(label);
        const input = document.createElement("input");
        input.type = "text";
        input.maxLength = 4000;
        input.value = managedPrompt;
        input.setAttribute("aria-label", label);
        input.setAttribute("data-settings-focus-key", "lan-codex-prompt");
        input.addEventListener("input", () => { managedPrompt = input.value; });
        const submit = () => {
          const prompt = managedPrompt.trim();
          if (!prompt) return;
          managedPrompt = "";
          input.value = "";
          act({ op: "managedCodexPrompt", prompt });
        };
        input.addEventListener("keydown", event => {
          if (event.key === "Enter" && !event.isComposing) { event.preventDefault(); submit(); }
        });
        task.controlElement.appendChild(input);
        button(task, zh ? "开始" : "Start", "codex-prompt-submit", submit);
      }
      if (managed.reply) row(zh ? "Codex 回复" : "Codex reply", managed.reply);
      if (managed.unsupported) row(title, zh ? "这个请求需要其他交互方式。可停止当前计划。" : "This request needs a different interaction. You can stop this plan.");
      if (managedQuestion?.prompts || managedQuestion?.kind === "question" && managedQuestion.freeText) {
        const prompts = managedQuestion.prompts ?? [managedQuestion];
        const picks = managedForm?.picks ?? Array(prompts.length).fill(-1);
        let confirmation;
        const canSend = () => picks.every((pick, index) => typeof pick === "string"
          ? pick.trim().length > 0 && pick.isWellFormed() && !prompts[index].options.some(option => option.label === pick.trim()) &&
            !/[\p{Cc}\p{Cf}]/u.test(pick)
          : pick >= 0);
        row(prompts.length > 1 ? (zh ? "Codex 问卷" : "Codex questionnaire") : "Codex",
          managedQuestion.shared ? (zh ? "已分享给一台手机。" : "Shared with one phone.") : "");
        prompts.forEach((prompt, step) => {
          const optionButtons = [];
          row(prompt.question);
          prompt.options.forEach((option, choice) => {
            const selected = picks[step] === choice;
            const select = button(row(option.label, option.description), selected ? (zh ? "已选" : "Selected")
              : (zh ? "选择" : "Select"), "codex-form-" + step + "-" + choice, () => {
                managedForm = { id: managedQuestion.id, picks: picks.with(step, choice) };
                core.ops.requestRender({ content: true, preserveScroll: true });
              });
            select.setAttribute("aria-pressed", String(selected));
            optionButtons.push(select);
          });
          if (prompt.freeText) {
            const name = zh ? "自定义回答" : "Custom answer";
            const field = row(name);
            const input = document.createElement("input");
            input.type = "text";
            input.maxLength = 400;
            input.value = typeof picks[step] === "string" ? picks[step] : "";
            input.setAttribute("aria-label", name + " · " + prompt.question);
            input.setAttribute("data-settings-focus-key", "lan-codex-custom-" + step);
            input.addEventListener("input", () => {
              picks[step] = input.value;
              managedForm = { id: managedQuestion.id, picks };
              for (const option of optionButtons) {
                option.setAttribute("aria-pressed", "false");
                option.textContent = zh ? "选择" : "Select";
              }
              if (confirmation) confirmation.disabled = !canSend();
            });
            field.controlElement.appendChild(input);
          }
        });
        const caption = prompts.length > 1 ? (zh ? "提交整组" : "Submit all answers") : (zh ? "提交回答" : "Submit answer");
        confirmation = button(row(caption), zh ? "确认" : "Confirm", "codex-form-confirm", () => {
          if (!canSend()) return;
          const answers = picks.map(pick => typeof pick === "string" ? pick.trim() : pick);
          managedForm = undefined;
          act(prompts.length > 1 ? { op: "managedCodexFormAnswer", requestId: managedQuestion.id, choices: answers }
            : { op: "managedCodexAnswer", requestId: managedQuestion.id, choice: answers[0] });
        });
        confirmation.disabled = !canSend();
      } else if (managedQuestion) {
        const selection = managedChoice?.id === managedQuestion.id ? managedChoice.index : -1;
        const command = managedQuestion.kind === "command";
        row(command ? (zh ? "Codex 命令审批" : "Codex command approval") : managedQuestion.question,
          command ? managedQuestion.question : managedQuestion.shared ? (zh ? "已分享给一台手机。" : "Shared with one phone.") : "");
        managedQuestion.options.forEach((option, choice) => {
          const label = command && zh ? ["仅允许一次", "拒绝命令"][choice] : option.label;
          button(row(label, option.description), selection === choice ? (zh ? "确认" : "Confirm")
            : (zh ? "选择" : "Select"), "codex-choice-" + choice, () => {
            if (selection === choice) {
              managedChoice = undefined;
              act({ op: "managedCodexAnswer", requestId: managedQuestion.id, choice });
            } else {
              managedChoice = { id: managedQuestion.id, index: choice };
              core.ops.requestRender({ content: true, preserveScroll: true });
            }
          });
        });
      }
    }
    if (lan?.unsavedRevocation) {
      const messages = {
        zh: ["撤权未保存，当前已限制访问。重启插件后旧权限可能恢复，请在重启前重试。", "重试保存"],
        en: ["Access restricted. Changes were not saved. Retry before restarting the plugin or old permissions may return.", "Retry save"],
        ja: ["アクセスは制限中です。保存に失敗したため、再起動で以前の権限が戻る恐れがあります。再起動前に再試行してください。", "保存を再試行"],
        ko: ["접근을 제한했지만 저장하지 못했습니다. 재시작하면 이전 권한이 복원될 수 있으니 먼저 다시 저장하세요.", "다시 저장"],
        es: ["Acceso restringido. No se guardó el cambio. Reintenta antes de reiniciar el complemento o podrían volver los permisos anteriores.", "Reintentar guardado"],
      };
      const [warning, retry] = messages[core.state.snapshot?.lang] || messages.en;
      const item = row(network, warning);
      item.descriptionElement.setAttribute("role", "alert");
      button(item, retry, "retry-save", () => act({ op: "retrySave" }));
    } else if (state.failed) row(network, error).descriptionElement.setAttribute("role", "alert");
    if (!lan?.running) {
      if (!state.hosts?.length) row(network, absent);
      for (const host of state.hosts || []) {
        button(row(host, help), start, "start-" + host, () => act({ op: "start", host }));
      }
    } else {
      button(row(lan.name, lan.host + ":" + lan.port), stop, "stop", () => act({ op: "stop" }));
      const [relay, relayDescription, startRelay, stopRelay, relayNotices, relayHistory] =
        relayLabels[core.state.snapshot?.lang] || relayLabels.en;
      button(row(relay, lan.relayActive ? [lan.relayNotices ? relayNotices : relayDescription,
        ...(lan.relayReads ? [relayHistory] : []),
        ...(lan.relayDecisions ? [zh ? "受管 Codex 请求可逐次分享。" : "Individual Codex request sharing enabled."] : [])].join(" ") : ""),
        lan.relayActive ? stopRelay : startRelay, "relay",
        () => act({ op: lan.relayActive ? "relayStop" : "relayStart" }));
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
        if (typeof lan.invite.text === "string") {
          const disclosure = document.createElement("details");
          disclosure.dataset.manualInvitation = "";
          const summary = document.createElement("summary");
          const zh = core.state.snapshot?.lang === "zh";
          summary.textContent = zh ? "手动配对用的邀请文本" : "Invitation text for manual pairing";
          disclosure.append(summary);
          disclosure.ontoggle = () => {
            disclosure.querySelector("pre")?.remove();
            if (!disclosure.open || Date.now() >= lan.invite.expires) return;
            const value = document.createElement("pre");
            value.style.cssText = "white-space:pre-wrap;overflow-wrap:anywhere;user-select:text";
            value.textContent = lan.invite.text;
            disclosure.append(value);
          };
          box.append(disclosure);
        }
        rows.push(box);
      }
      if (state.questionsAvailable) button(row(question, questionHint),
        state.questionsEnabled ? disableQuestions : enableQuestions, "questions-enabled",
        () => act({ op: "questionsEnabled", allowed: !state.questionsEnabled }));
      if (state.questionsAvailable) button(row(approval, approvalHint),
        state.approvalsEnabled ? disableApprovals : enableApprovals, "approvals-enabled",
        () => act({ op: "approvalsEnabled", allowed: !state.approvalsEnabled }));
    }
    for (const device of lan?.devices || []) {
      const active = lan.running && device.online;
      const relayOnly = (lan.relayReads || lan.relayDecisions) && device.relayOnline && !active;
      const connection = relayOnly ? (core.state.snapshot?.lang === "zh" ? "中继在线" : "Online via relay") : active ? online : offline;
      const item = row(device.name + " · " + device.code + " · " + connection, scope);
      const id = device.id;
      if (active && lan.relayActive && (device.profilePending || !lan.devices.some(d => d.profilePending))) {
        const zh = core.state.snapshot?.lang === "zh";
        const pending = device.profilePending;
        const label = pending ? (zh ? "等待手机领取" : "Awaiting pickup") : (zh ? "中继配置" : "Relay setup");
        button(row(label + " · " + device.code),
          pending ? (zh ? "取消分享" : "Cancel sharing") : (zh ? "分享中继配置" : "Share relay setup"),
          "relay-profile-" + id, () => act({ op: pending ? "cancelRelayProfile" : "shareRelayProfile", id }));
      }
      if (lan.running) button(item, device.allowed ? unshare : share, "grant-" + id,
        () => act({ op: "grant", id, allowed: !device.allowed }));
      if (lan.running && device.allowed) {
        const [title, enable, disable, description] = activityLabels[core.state.snapshot?.lang] || activityLabels.en;
        button(row(title + " · " + device.code, description), device.activity ? disable : enable,
          "activity-" + id, () => act({ op: "activity", id, allowed: !device.activity }));
      }
      const claudeAlerts = device.claudeAlerts ? (zh ? " · 可提醒" : " · reminders enabled") : "";
      if ((active || device.claudeAlerts) && device.allowed && state.questionsEnabled) for (const item of state.questionRows ?? []) {
        const zh = core.state.snapshot?.lang === "zh";
        const title = item.promptCount ? (zh ? "手机问卷 · " + item.promptCount + " 道题" : item.promptCount + " questions")
          : item.multiple ? (zh ? "手机多选提问" : "Multiple-choice question") : question;
        button(row(title + " · " + device.code + " · Claude Code " + item.sessionCode + claudeAlerts, item.question), shareQuestion,
          "question-" + id + "-" + item.id, () => act({ op: "shareQuestion", id, requestId: item.id }));
      }
      if (device.allowed && managedQuestion && !managedQuestion.shared &&
          (managedQuestion.kind === "command" || state.questionsEnabled)) {
        const command = managedQuestion.kind === "command";
        const title = managedQuestion.prompts ? (zh ? "Codex 问卷 · " + managedQuestion.prompts.length + " 道题"
          : "Codex questionnaire · " + managedQuestion.prompts.length + " questions") : "Codex";
        if (active || device.decisionAlerts) button(row(title + " · " + device.code + (zh ? " · 直连" : " · Direct") +
          (device.decisionAlerts ? (zh ? " · 可提醒" : " · reminders enabled") : ""),
          managedQuestion.question), command ? shareApproval : shareQuestion, "codex-share-" + id,
          () => act({ op: command ? "shareManagedCommand" : "shareQuestion", id, requestId: managedQuestion.id }));
        if (device.relayDecision) button(row(title + " · " + device.code + (zh ? " · 中继" : " · Relay") +
          (device.relayDecisionAlerts ? (zh ? " · 可提醒" : " · reminders enabled") : ""),
          managedQuestion.question), command ? shareApproval : shareQuestion, "codex-relay-share-" + id,
          () => act({ op: command ? "shareRelayCommand" : "shareRelayQuestion", id, requestId: managedQuestion.id }));
      }
      if ((active || device.claudeAlerts) && device.allowed && state.approvalsEnabled) for (const item of state.approvalRows ?? []) {
        button(row(approval + " · " + device.code + " · Claude Code " + item.sessionCode + claudeAlerts, item.question), shareApproval,
          "approval-" + id + "-" + item.id, () => act({ op: "shareApproval", id, requestId: item.id }));
      }
      if (lan.running && device.online && device.allowed && state.targets?.length) {
        const expanded = chatDevice === id;
        button(row(chat + " · " + device.code, hint), expanded ? hideChat : select, "chat-" + id, () => {
          chatDevice = expanded ? null : id;
          core.ops.requestRender({ content: true, preserveScroll: true });
        });
        for (const target of state.targets) {
          const mode = device.chats?.[target.id];
          if (!expanded && !mode) continue;
          const grant = value => act({ op: "chat", id, sessionId: target.id, mode: value });
          const line = row(target.project, target.title + (mode ? " · " + (mode === "write" ? write : read) : ""));
          if (mode !== "read") button(line, read, "read-" + id + "-" + target.id, () => grant("read"));
          if (mode !== "write") button(line, write, "write-" + id + "-" + target.id, () => grant("write"));
          if (mode === "write") button(line, core.state.snapshot?.lang === "zh" ? "核对项目文件" : "Verify project file",
            "project-file-" + id + "-" + target.id, () => act({ op: "projectFile", id, sessionId: target.id }));
          if (mode) button(line, disconnect, "end-" + id + "-" + target.id, () => grant(null));
        }
      }
      if (lan.relayReads && device.relayOnline && device.allowed && state.targets?.length) {
        const zh = core.state.snapshot?.lang === "zh";
        const expanded = relayDevice === id;
        const canWrite = lan.relayWrites && device.relayInteractive;
        const title = canWrite ? (zh ? "中继会话授权" : "Relay session access")
          : (zh ? "中继只读历史" : "Relay history (read-only)");
        const writable = zh ? "中继允许发送" : "Relay sending allowed";
        button(row(title + " · " + device.code), expanded ? hideChat : select, "relay-read-device-" + id, () => {
          relayDevice = expanded ? null : id;
          core.ops.requestRender({ content: true, preserveScroll: true });
        });
        for (const target of state.targets) {
          const reading = device.relayReads?.includes(target.id);
          const writing = device.relayWrites?.includes(target.id);
          if (!expanded && !reading && !writing) continue;
          const line = row(target.project, target.title + (writing ? " · " + writable : reading ? " · " + read : ""));
          const grant = (allowed, mode) => act({ op: "relayHistory", id, sessionId: target.id, allowed, ...(mode ? { mode } : {}) });
          if (!reading) button(line, read, "relay-read-" + id + "-" + target.id, () => grant(true));
          if (canWrite && !writing) button(line, write, "relay-write-" + id + "-" + target.id, () => grant(true, "write"));
          if (reading || writing) button(line, disconnect, "relay-end-" + id + "-" + target.id, () => grant(false));
        }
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
