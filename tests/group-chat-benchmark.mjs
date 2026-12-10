import { DatabaseSync } from 'node:sqlite';
import { performance } from 'node:perf_hooks';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const sampleCount = Number(process.env.GROUP_BENCH_SAMPLES || 30);
if (!Number.isInteger(sampleCount) || sampleCount < 10) {
  throw new Error('GROUP_BENCH_SAMPLES must be an integer of at least 10.');
}

const wsUrl = 'ws://localhost:8081';
const databasePath = fileURLToPath(new URL('../database/chat.db', import.meta.url));
const suffix = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 5)}`;
const users = [`bench${suffix}a`, `bench${suffix}b`, `bench${suffix}c`];
const group = `#g${suffix}`;
const password = `benchmark-${suffix}-password`;
const messageText = 'x'.repeat(200);
const clients = [];
const registeredUsers = [];

function makeClient(user) {
  const ws = new WebSocket(`${wsUrl}/?user=${encodeURIComponent(user)}&protocol=json`);
  const waiters = [];

  ws.addEventListener('message', event => {
    let message;
    try {
      message = JSON.parse(event.data);
    } catch (error) {
      for (const waiter of waiters.splice(0)) {
        clearTimeout(waiter.timer);
        waiter.reject(error);
      }
      return;
    }

    for (let i = waiters.length - 1; i >= 0; i--) {
      const waiter = waiters[i];
      if (waiter.predicate(message)) {
        waiters.splice(i, 1);
        clearTimeout(waiter.timer);
        waiter.resolve({ message, receivedAt: performance.now() });
      }
    }
  });

  ws.addEventListener('open', () => {
    ws.send(JSON.stringify({
      type: 'REGISTER',
      id: `register-${user}`,
      from: user,
      ts: Date.now(),
      text: password
    }));
  });

  return {
    user,
    ws,
    waitFor(predicate, timeoutMs = 10000) {
      return new Promise((resolve, reject) => {
        const waiter = {
          predicate,
          resolve,
          reject,
          timer: setTimeout(() => {
            const index = waiters.indexOf(waiter);
            if (index >= 0) waiters.splice(index, 1);
            reject(new Error(`Timed out waiting for a message from ${user}.`));
          }, timeoutMs)
        };
        waiters.push(waiter);
      });
    }
  };
}

function summarize(values) {
  const sorted = [...values].sort((a, b) => a - b);
  const middle = Math.floor(sorted.length / 2);
  const median = sorted.length % 2
    ? sorted[middle]
    : (sorted[middle - 1] + sorted[middle]) / 2;
  return {
    medianMs: Number(median.toFixed(3)),
    p95Ms: Number(sorted[Math.ceil(sorted.length * 0.95) - 1].toFixed(3))
  };
}

async function closeClient(client) {
  if (client.ws.readyState === WebSocket.CLOSED) return;
  await new Promise(resolve => {
    const timer = setTimeout(resolve, 2000);
    client.ws.addEventListener('close', () => {
      clearTimeout(timer);
      resolve();
    }, { once: true });
    if (client.ws.readyState === WebSocket.OPEN) client.ws.close();
  });
}

function removeBenchmarkData() {
  if (registeredUsers.length === 0) return;
  const db = new DatabaseSync(databasePath);
  const placeholders = registeredUsers.map(() => '?').join(',');
  try {
    db.exec('BEGIN');
    db.prepare(
      `DELETE FROM messages WHERE sender IN (${placeholders}) OR recipient IN (${placeholders}) OR recipient = ?`
    ).run(...registeredUsers, ...registeredUsers, group);
    db.prepare(
      `DELETE FROM group_members WHERE group_name = ? OR user_name IN (${placeholders})`
    ).run(group, ...registeredUsers);
    db.prepare('DELETE FROM chat_groups WHERE name = ?').run(group);
    db.prepare(`DELETE FROM users WHERE name IN (${placeholders})`).run(...registeredUsers);
    db.exec('COMMIT');
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  } finally {
    db.close();
  }
}

async function run() {
  for (const user of users) {
    const client = makeClient(user);
    clients.push(client);
    const { message: auth } = await client.waitFor(
      message => message.type === 'AUTH_OK' || message.type === 'ERR'
    );
    if (auth.type !== 'AUTH_OK') throw new Error(`Could not create benchmark account ${user}: ${auth.text}`);
    registeredUsers.push(user);
  }

  const pingId = `ping-${suffix}`;
  const pong = clients[0].waitFor(message => message.type === 'PONG' && message.id === pingId);
  clients[0].ws.send(JSON.stringify({
    type: 'PING',
    id: pingId,
    from: users[0],
    ts: Date.now(),
    text: ''
  }));
  await pong;

  const groupId = `group-${suffix}`;
  const groupCreated = clients[0].waitFor(
    message => message.type === 'GROUP_CREATED' && message.id === groupId
  );
  clients[0].ws.send(JSON.stringify({
    type: 'GROUP_CREATE',
    id: groupId,
    from: users[0],
    to: group,
    ts: Date.now(),
    text: `${users[1]},${users[2]}`
  }));
  await groupCreated;

  async function measure(mode, index) {
    const id = `${mode}-${suffix}-${index}`;
    const recipients = mode === 'direct' ? [clients[1]] : [clients[1], clients[2]];
    const arrivals = recipients.map(client =>
      client.waitFor(message => message.type === 'MSG' && message.id === id)
    );
    const started = performance.now();
    clients[0].ws.send(JSON.stringify({
      type: 'MSG',
      id,
      from: users[0],
      to: mode === 'direct' ? users[1] : group,
      ts: Date.now(),
      text: messageText
    }));
    const receivedAt = await Promise.all(arrivals);
    return Math.max(...receivedAt.map(arrival => arrival.receivedAt)) - started;
  }

  const direct = [];
  const groupChat = [];
  for (let i = 0; i < sampleCount; i++) {
    direct.push(await measure('direct', i));
    groupChat.push(await measure('group', i));
  }

  console.log(JSON.stringify({
    environment: {
      node: process.version,
      websocket: wsUrl,
      protocol: 'JSON',
      connectedClients: 3,
      messageBodyBytes: Buffer.byteLength(messageText),
      samplesPerMode: sampleCount
    },
    measurement: 'Elapsed time from sender send to the last intended remote recipient receiving the message.',
    results: {
      directToOneRecipient: summarize(direct),
      groupToTwoRecipients: summarize(groupChat)
    }
  }, null, 2));
}

try {
  await run();
} finally {
  await Promise.all(clients.map(closeClient));
  removeBenchmarkData();
}
