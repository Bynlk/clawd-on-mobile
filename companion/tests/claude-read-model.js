"use strict";

function reply(res, body, first, sample, apiCalls, question = false) {
  const tool = question ? { type: "tool_use", id: "toolu_isolated_question", name: "AskUserQuestion",
    input: { questions: [{ header: "Fixture", question: "Which sample?", multiSelect: false,
      options: [{ label: "Alpha", description: "First sample" }, { label: "Bravo", description: "Second sample" }] }] } }
    : { type: "tool_use", id: "toolu_isolated_read", name: "Read", input: { file_path: sample } };
  const block = first ? tool
    : { type: "text", text: "Isolated done" };
  const end = first ? "tool_use" : "end_turn";
  const base = { id: "msg_isolated_" + apiCalls, type: "message", model: "claude-opus-4-6", role: "assistant",
    content: [], usage: { input_tokens: 10, output_tokens: 10 }, stop_reason: null, stop_sequence: null };
  if (!body.stream) {
    res.writeHead(200, { "Content-Type": "application/json" });
    return res.end(JSON.stringify({ ...base, content: [block], stop_reason: end }));
  }
  const events = [
    { type: "message_start", message: base },
    { type: "content_block_start", index: 0, content_block: first ? { ...block, input: {} } : { ...block, text: "" } },
    { type: "content_block_delta", index: 0, delta: first ? { type: "input_json_delta", partial_json: JSON.stringify(block.input) }
      : { type: "text_delta", text: block.text } },
    { type: "content_block_stop", index: 0 },
    { type: "message_delta", delta: { stop_reason: end, stop_sequence: null }, usage: { output_tokens: 10 } },
    { type: "message_stop" },
  ];
  res.writeHead(200, { "Content-Type": "text/event-stream" });
  return res.end(events.map(e => "event: " + e.type + "\ndata: " + JSON.stringify(e) + "\n\n").join(""));
}

module.exports = { reply };
