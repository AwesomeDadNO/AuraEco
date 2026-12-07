// Test-only: a simulated Matter dimmable light (matter.js) to commission against.
// Manual pairing code for passcode 20202021 / discriminator 3840: 34970112332.
import { ServerNode, Environment, Logger, LogLevel } from "@matter/main";
import { DimmableLightDevice } from "@matter/main/devices/dimmable-light";
try { Logger.level = LogLevel.WARN; } catch {}
const env = Environment.default;
env.vars.set("path.root", process.env.FAKE_LIGHT_DATA);
env.vars.set("storage.path", process.env.FAKE_LIGHT_DATA); // matter.js keeps its fabric and node data here
const node = await ServerNode.create({
  id: "fake-light",
  network: { port: 5541 },
  commissioning: { passcode: 20202021, discriminator: 3840 },
  productDescription: { name: "Aura test lamp", deviceType: DimmableLightDevice.deviceType },
  basicInformation: { vendorName: "Aura", vendorId: 0xfff1, productName: "Test lamp", productId: 0x8000, nodeLabel: "Test lamp", serialNumber: "aura-test-1" },
});
const light = await node.add(DimmableLightDevice);
light.events.onOff.onOff$Changed.on((v) => console.log("fake-light: on =", v));
light.events.levelControl.currentLevel$Changed.on((v) => console.log("fake-light: level =", v));
await node.run();
