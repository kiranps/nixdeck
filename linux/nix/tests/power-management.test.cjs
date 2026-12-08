const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");

const fixtures = JSON.parse(fs.readFileSync(process.argv[2], "utf8"));
const prefix = "org.freedesktop.login1.";
const scenarios = {
  powerOff: ["power-off"],
  suspend: ["suspend"],
  both: ["power-off", "suspend"],
};
const actions = [
  "power-off", "power-off-multiple-sessions", "power-off-ignore-inhibit",
  "suspend", "suspend-multiple-sessions", "suspend-ignore-inhibit",
  "reboot", "reboot-multiple-sessions", "reboot-ignore-inhibit",
  "hibernate", "hybrid-sleep", "power-off-unrelated",
];

function loadRules(source) {
  const rules = [];
  vm.runInNewContext(source, {
    polkit: { addRule: rule => rules.push(rule), Result: { YES: "yes" } },
  });
  return rules;
}

function authorize(rules, action, user) {
  return rules.map(rule => rule({ id: action }, { user })).find(result => result !== undefined);
}

const baselineRules = loadRules(fixtures.baseline);

for (const [name, selected] of Object.entries(scenarios)) {
  const rules = loadRules(fixtures[name]);
  assert.equal(rules.length, baselineRules.length + 1, `${name}: add exactly one rule`);
  const allowed = selected.flatMap(action => [action, `${action}-multiple-sessions`]);
  for (const user of ["nixdeck", "root", "desktop-user", "dhcpcd", "nixdeck-other"]) {
    for (const action of actions) {
      const expected = user === "nixdeck" && allowed.includes(action) ? "yes" : undefined;
      assert.equal(authorize(rules, prefix + action, user), expected, `${name}: ${user}, ${action}`);
    }
    assert.equal(authorize(rules, "org.freedesktop.systemd1.manage-units", user), undefined);
  }
}

// Nixdeck's rule must append to existing host rules rather than replace them.
const mergedRules = loadRules(fixtures.merged);
assert.equal(mergedRules.length, baselineRules.length + 2);
assert.equal(authorize(mergedRules, "example.host-action", "desktop-user"), "yes");
assert.equal(authorize(mergedRules, prefix + "suspend", "nixdeck"), "yes");
console.log("Nixdeck power-management policy checks passed.");
