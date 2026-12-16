"use strict";

globalThis.CompanionProbe = {
  loaded: false,
  init(core) {
    this.loaded = core === globalThis.ClawdSettingsCore;
  },
};
