// Test-only virtual Matter dimmable light device using official matter.js ServerNode.
// Default manual pairing code for passcode 20202021 / discriminator 3840: 34970112332.
import { ServerNode, Environment, Logger, LogLevel } from "@matter/main";
import { DimmableLightDevice } from "@matter/main/devices/dimmable-light";

try {
  Logger.level = LogLevel.WARN;
} catch {}

const dataDir = process.env.VIRTUAL_MATTER_DATA || "/tmp/aura-virtual-matter-test";
const udpPort = Number(process.env.VIRTUAL_MATTER_PORT || 5541);
const env = Environment.default;
env.vars.set("path.root", dataDir);
env.vars.set("storage.path", dataDir);

const node = await ServerNode.create({
  id: "aura-virtual-light",
  network: { port: udpPort },
  commissioning: { passcode: 20202021, discriminator: 3840 },
  productDescription: { name: "Aura Virtual Light", deviceType: DimmableLightDevice.deviceType },
  basicInformation: {
    vendorName: "AuraTest",
    vendorId: 0xfff1,
    productName: "Virtual Dimmable Light",
    productId: 0x8000,
    nodeLabel: "Virtual Light",
    serialNumber: "aura-virtual-001",
  },
});

const light = await node.add(DimmableLightDevice);
light.events.onOff.onOff$Changed.on((v) => console.log("virtual-light: on =", v));
console.log(`VIRTUAL_MATTER_READY port=${udpPort} manual_code=34970112332`);
await node.run();
