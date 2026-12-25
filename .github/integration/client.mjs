// Drives the integration test: mineflayer clients join through Velocity while the backends are
// stopped and kicked from their consoles. Prints PASS/FAIL per flow; exits 1 if any flow failed.
import fs from 'node:fs';
import http from 'node:http';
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

// A fake Pelican panel: the client API's resources and power endpoints for m4u and the lobby.
// Power actions act like Wings: restart = stop + start again, stop = stop, start = start.
const UUIDS = { '00000000-0000-4000-8000-000000000001': 'm4u', '00000000-0000-4000-8000-000000000002': 'lobby' };
const powerCalls = [];
// Whether the server's java process is alive, by the pid run.sh wrote (never by matching command lines:
// pgrep -f also matched the shell that ran it, so a stopped server looked running).
const running = (server) => {
  try {
    process.kill(Number(fs.readFileSync(`${work}/${server}/pid`, 'utf8').trim()), 0);
    return true;
  } catch {
    return false;
  }
};
const panel = http.createServer((req, res) => {
  const match = req.url.match(/^\/api\/client\/servers\/([0-9a-f-]{36})\/(resources|power)$/);
  const server = match && UUIDS[match[1]];
  if (!server || req.headers.authorization !== `Bearer ${process.env.ONETWORK_PELICAN_API_KEY}`) {
    res.writeHead(server ? 403 : 404).end('{}');
    return;
  }
  if (match[2] === 'resources' && req.method === 'GET') {
    const state = running(server) ? 'running' : 'offline';
    res.writeHead(200, { 'Content-Type': 'application/json' })
      .end(JSON.stringify({ object: 'stats', attributes: { current_state: state, is_suspended: false, resources: {} } }));
    return;
  }
  let body = '';
  req.on('data', (chunk) => { body += chunk; });
  req.on('end', () => {
    const signal = JSON.parse(body || '{}').signal;
    powerCalls.push(`${server} ${signal}`);
    console.log(`fake Pelican: ${server} ${signal}`);
    if (signal === 'restart') fs.writeFileSync(`${work}/${server}/restart.flag`, 'pelican');
    if (signal === 'start') fs.writeFileSync(`${work}/${server}/start.flag`, 'pelican');
    if (signal === 'restart' || signal === 'stop') send(server, 'stop');
    res.writeHead(204).end();
  });
});
await new Promise((resolve) => panel.listen(Number(process.env.PELICAN_PORT), '127.0.0.1', resolve));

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

const received = () => {
  try { return fs.readFileSync(`${work}/m4u/bridge-received.log`, 'utf8'); } catch { return ''; }
};
const onM4u = (bot) => bot.game.gameMode === 'creative';
const inLobby = (bot) => bot.game.gameMode === 'adventure';
let crowd = [];

await flow('B1: a player cannot send on the bridge channel', async () => {
  const faker = await connect('Faker1');
  crowd.push(faker);
  await waitFor(() => onM4u(faker), 15000, 'creative (m4u)');
  await waitFor(() => received().includes('"type":"states"'), 20000, 'the first states push at m4u');
  faker._client.write('custom_payload', {
    channel: 'onetwork:bridge',
    data: Buffer.from('{"v":1,"type":"stopping","id":"fake-from-player"}', 'utf8'),
  });
  await waitFor(() => log('velocity').includes('Dropped a bridge message sent by player Faker1'), 10000, 'the drop in the proxy log');
  await sleep(3000);
  expect(!received().includes('fake-from-player'), 'the backend received the player\'s fake bridge message');
  expect(!/Server m4u is now stopping/.test(log('velocity')), 'the fake message changed m4u\'s state');
});

await flow('the bridge gets states and a hello name check', async () => {
  const states = received().split('\n').filter((line) => line.includes('"type":"states"'));
  expect(states.length > 0, 'no states message');
  const last = JSON.parse(states.at(-1));
  expect(last.v === 2 && Array.isArray(last.groups), `bad states message: ${states.at(-1)}`);
  expect(last.groups.some((group) => group.name === 'm4u' && group.state === 'ONLINE'), `m4u not ONLINE in ${states.at(-1)}`);
});

await flow('/network send all moves everyone in waves and back', async () => {
  for (const name of ['Crowd1', 'Crowd2']) {
    const bot = await connect(name);
    crowd.push(bot);
  }
  await waitFor(() => crowd.every(onM4u), 15000, 'everyone on m4u');
  send('velocity', 'network send all lobby');
  await waitFor(() => crowd.every(inLobby), 30000, 'everyone in the lobby');
  await waitFor(() => /Transfer #\d+ to lobby finished/.test(log('velocity')), 15000, 'the finished line');
  send('velocity', 'network send all m4u');
  await waitFor(() => crowd.every(onM4u), 30000, 'everyone back on m4u');
});

await flow('a stop countdown can be cancelled, and Pelican is never called for it', async () => {
  send('velocity', 'network stop m4u 60s itest');
  await waitFor(() => /Console asked m4u to stop in 60 s/.test(log('velocity')), 10000, 'the stop request');
  await waitFor(() => /Server m4u is now stopping/.test(log('velocity')), 15000, 'STOPPING from countdown-scheduled');
  send('velocity', 'network stop cancel m4u');
  await waitFor(() => received().includes('"type":"cancel-request"'), 10000, 'the cancel at m4u');
  await waitFor(() => /Server m4u is now online/.test(log('velocity').split('is now stopping').at(-1)), 15000, 'back to online');
  await sleep(3000);
  expect(powerCalls.length === 0, `Pelican was called: ${powerCalls.join(', ')}`);
  expect(crowd.every(onM4u), 'players were moved for a cancelled stop');
});

await flow('an announced restart moves players early, then Pelican restarts m4u once', async () => {
  send('velocity', 'network restart m4u 20s itest');
  await waitFor(() => /Console asked m4u to restart in 20 s/.test(log('velocity')), 10000, 'the restart request');
  await waitFor(() => received().includes('"type":"countdown-request"'), 10000, 'the request at m4u');
  await waitFor(() => /Server m4u is now restarting/.test(log('velocity')), 10000, 'RESTARTING from countdown-scheduled');
  await waitFor(() => crowd.every(inLobby), 30000, 'everyone moved early');
  expect(powerCalls.length === 0, 'Pelican was called before the end');
  await waitFor(() => crowd.every((bot) => bot.chatLines.some((line) => line.includes('M4U is restarting'))), 10000, 'the restart message');
  expect(crowd.every((bot) => bot.ended === undefined), 'a player was disconnected');
  await waitFor(() => powerCalls.includes('m4u restart'), 30000, 'Pelican restart at the end');
  await waitFor(() => /Server m4u is now online/.test(log('velocity').split('is now restarting').at(-1)), 240000, 'm4u back online');
  expect(powerCalls.filter((call) => call === 'm4u restart').length === 1, `Pelican calls: ${powerCalls.join(', ')}`);
  send('velocity', 'network servers');
  await waitFor(() => /M4U \(m4u, game/.test(log('velocity')), 10000, 'the servers list');
});

for (const bot of crowd) {
  try { bot.quit(); } catch { /* already gone */ }
}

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

await flow('/network start starts m4u through Pelican', async () => {
  send('velocity', 'network start m4u');
  await waitFor(() => powerCalls.includes('m4u start'), 15000, 'Pelican start');
  await waitFor(() => /Console starts m4u through Pelican/.test(log('velocity')), 5000, 'the log line with who did it');
  await waitFor(() => running('m4u'), 30000, 'm4u to start');
  await waitFor(() => /Server m4u is now online/.test(log('velocity').split('Console starts m4u through Pelican').at(-1)), 240000,
    'm4u online again');
});

await flow('no oNetwork errors in the proxy log', async () => {
  const lines = log('velocity').split('\n');
  const errors = lines.filter((line) => /ERROR\]/.test(line) && /onetwork/i.test(line));
  const traces = lines.filter((line) => line.includes('de.drhadrian.oNetwork') && /\bat /.test(line));
  expect(errors.length === 0 && traces.length === 0, `${[...errors, ...traces].slice(0, 5).join(' | ')}`);
  expect(/oNetwork \S+ enabled\./.test(log('velocity')), 'no "oNetwork … enabled." line');
});

fs.writeFileSync(`${work}/client/results.txt`, `${results.join('\n')}\n`);
panel.close();
for (const bot of [tester2, tester3]) {
  try { bot?.quit(); } catch { /* already gone */ }
}
process.exit(failed ? 1 : 0);
