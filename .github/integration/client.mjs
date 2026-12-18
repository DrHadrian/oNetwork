// Drives the integration test: mineflayer clients join through Velocity while the backends are
// stopped and kicked from their consoles. Prints PASS/FAIL per flow; exits 1 if any flow failed.
import fs from 'node:fs';
import mineflayer from 'mineflayer';

const work = process.env.WORK;
const version = mineflayer.testedVersions.at(-1);
const results = [];
let failed = false;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const send = (server, command) => fs.appendFileSync(`${work}/${server}/cmd.txt`, `${command}\n`);
const log = (server) => fs.readFileSync(`${work}/${server}/server.log`, 'utf8');

async function waitFor(check, ms, what) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    if (check()) return;
    await sleep(250);
  }
  throw new Error(`timed out waiting for ${what}`);
}

function connect(name) {
  return new Promise((resolve, reject) => {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25577, username: name, version, auth: 'offline' });
    bot.chatLines = [];
    bot.on('messagestr', (message) => bot.chatLines.push(message));
    bot.on('kicked', (reason) => { bot.kickReason = typeof reason === 'string' ? reason : JSON.stringify(reason); });
    bot.on('end', (reason) => { bot.ended = reason ?? 'ended'; });
    bot.on('error', (error) => { bot.lastError = error; });
    const timer = setTimeout(() => reject(new Error(`${name} didn't spawn (kicked: ${bot.kickReason}, error: ${bot.lastError})`)), 60000);
    bot.once('spawn', () => { clearTimeout(timer); resolve(bot); });
  });
}

async function flow(name, body) {
  try {
    await body();
    results.push(`PASS ${name}`);
  } catch (error) {
    failed = true;
    results.push(`FAIL ${name}: ${error.message}`);
  }
  console.log(results.at(-1));
}

function expect(condition, message) {
  if (!condition) throw new Error(message);
}

console.log(`client version ${version}`);
let tester2;
let tester3;

await flow('a player lands on m4u (join target 1)', async () => {
  const bot = await connect('Tester1');
  await waitFor(() => bot.game.gameMode === 'creative', 15000, 'creative (m4u)');
  bot.quit();
});

await flow('a ban-style kick disconnects the player and does not move them', async () => {
  const bot = await connect('Banned1');
  await waitFor(() => bot.game.gameMode === 'creative', 15000, 'creative (m4u)');
  send('m4u', 'kick Banned1 You are banned from this server.');
  await waitFor(() => bot.kickReason !== undefined, 20000, 'the kick');
  expect(bot.kickReason.toLowerCase().includes('banned'), `kick reason was ${bot.kickReason}`);
  expect(bot.game.gameMode !== 'adventure', 'the player was moved to the lobby');
});

await flow('/network status shows no failures', async () => {
  send('velocity', 'network status');
  await waitFor(() => /OK: \d+ · Warnings: \d+ · Failed: \d+/.test(log('velocity')), 15000, 'the status summary');
  const summary = log('velocity').match(/OK: \d+ · Warnings: \d+ · Failed: (\d+)/);
  expect(summary[1] === '0', `status reported failures: ${summary[0]}`);
});

await flow('m4u stops: the player ends up in the lobby with the restart message', async () => {
  tester2 = await connect('Tester2');
  await waitFor(() => tester2.game.gameMode === 'creative', 15000, 'creative (m4u)');
  send('m4u', 'stop');
  await waitFor(() => tester2.game.gameMode === 'adventure', 90000, 'adventure (lobby)');
  await waitFor(() => tester2.chatLines.some((line) => line.includes('M4U is restarting')), 15000, 'the restart message');
  expect(tester2.ended === undefined, `the player was disconnected: ${tester2.kickReason}`);
});

await flow('while m4u is down, a joining player lands in the lobby', async () => {
  await waitFor(() => log('m4u').includes('Closing Server') || log('m4u').includes('Stopping server'), 60000, 'm4u to stop');
  await sleep(5000); // a few ping rounds (interval 1s)
  tester3 = await connect('Tester3');
  await waitFor(() => tester3.game.gameMode === 'adventure', 20000, 'adventure (lobby)');
});

await flow('the lobby stops too: a clear disconnect message', async () => {
  send('lobby', 'stop');
  await waitFor(() => tester2.kickReason !== undefined, 90000, 'the disconnect');
  expect(tester2.kickReason.includes('is not available right now'), `disconnect reason was ${tester2.kickReason}`);
});

await flow('no oNetwork errors in the proxy log', async () => {
  const lines = log('velocity').split('\n');
  const errors = lines.filter((line) => /ERROR\]/.test(line) && /onetwork/i.test(line));
  const traces = lines.filter((line) => line.includes('de.drhadrian.oNetwork') && /\bat /.test(line));
  expect(errors.length === 0 && traces.length === 0, `${[...errors, ...traces].slice(0, 5).join(' | ')}`);
  expect(/oNetwork \S+ enabled\./.test(log('velocity')), 'no "oNetwork … enabled." line');
});

fs.writeFileSync(`${work}/client/results.txt`, `${results.join('\n')}\n`);
for (const bot of [tester2, tester3]) {
  try { bot?.quit(); } catch { /* already gone */ }
}
process.exit(failed ? 1 : 0);
