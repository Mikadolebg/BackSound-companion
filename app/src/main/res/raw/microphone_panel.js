// Run in the console's page by MicrophonePanel.kt. The panel keeps its look and its texts; what
// it starts and stops is the app's service. "Companion" is the app.
(() => {
  if (window.companion || !navigator.mediaDevices) return;
  if (typeof micStart !== "function" || typeof micStop !== "function") return;
  const devices = navigator.mediaDevices;
  const enumerate = devices.enumerateDevices.bind(devices);
  const show = renderMic, clear = micStop;
  let starting = false, live = false; // asked for, then taken by the console

  renderMic = () => {
    // Not before the page knows the console's settings: it would take the microphone for off.
    mic.running = live && !!status;
    mic.starting = starting && !!status;
    show();
  };
  const go = (device, taken) => {
    starting = !taken;
    live = taken;
    $("mic-device").value = device ? "device" : "";
    mic.message = [];
    renderMic();
  };
  const end = (...message) => {
    starting = live = false;
    clear(...message);
  };
  micStart = () => {
    if (starting || live) return;
    const device = $("mic-device").value === "device";
    go(device, false);
    Companion.start(device);
  };
  micStop = (...message) => {
    if (starting || live) Companion.stop();
    end(...message);
  };

  window.companion = {
    starting(device) { go(device, false); },
    live(device) { go(device, true); },
    level(peak) {
      mic.level = Math.max(peak, mic.level * 0.8);
      $("mic-meter").style.width = Math.round(mic.level * 100) + "%";
    },
    ended(message) {
      if (message) end(message);
      else if (starting || live) end();
    },
  };

  // The list the page makes: the default microphone, then the device's own sound.
  const name = Companion.deviceSound();
  devices.enumerateDevices = async () => (name ? [{ kind: "audioinput", deviceId: "device", label: name }] : []);
  // After the list the page asked for as it opened.
  enumerate().catch(() => []).then(listDevices).then(() => Companion.ready());
})();
