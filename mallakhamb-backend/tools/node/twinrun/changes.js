'use strict';
/**
 * The database side of the twin-run: a change stream over the private MongoDB that hands back, at each fence, the
 * changes made to the watched twin_test_* database since the previous fence.
 *
 * A fence is a write to a separate database (twin_test_fence). The oplog orders it after every write the server made
 * before it, so "everything seen before my fence came back" is exactly "everything the request wrote" - no sleeps
 * deciding what belongs to whom. Writes the server makes after it has answered (fire-and-forget) are caught by the
 * settle delay before the fence; a write later than that lands on the next exchange, and the replay shows it.
 */
const { BSON } = require('mongodb');

const FENCE_DB = 'twin_test_fence';

/** One change event, as stored in the corpus (canonical Extended JSON keeps ObjectId, Date, Long apart). */
function toRecord(event) {
  const out = { op: event.operationType, coll: event.ns.coll, key: event.documentKey?._id };
  if (event.fullDocument) out.doc = event.fullDocument;
  if (event.updateDescription) {
    const { updatedFields, removedFields, truncatedArrays } = event.updateDescription;
    out.set = updatedFields;
    if (removedFields?.length) out.unset = removedFields;
    if (truncatedArrays?.length) out.truncated = truncatedArrays;
  }
  return BSON.EJSON.serialize(out, { relaxed: false });
}

/** Watch `db` on `client` (a connected MongoClient on the private MongoDB). */
async function watchChanges(client, db, { settleMs = 40 } = {}) {
  const stream = client.watch([{ $match: { 'ns.db': { $in: [db, FENCE_DB] } } }]);
  const fences = client.db(FENCE_DB).collection('fence');
  let buffer = [];
  let fenceSeq = 0;
  const waiting = new Map();
  let failure = null;
  stream.on('change', (event) => {
    if (event.ns.db === FENCE_DB) {
      const resolve = waiting.get(event.documentKey._id);
      if (resolve) {
        waiting.delete(event.documentKey._id);
        resolve();
      }
      return;
    }
    if (event.operationType === 'invalidate' || event.operationType === 'dropDatabase') return;
    buffer.push(toRecord(event));
  });
  stream.on('error', (error) => { failure = error; });
  // The stream is open only once the server has answered the aggregate; a first fence proves it.
  const fence = async (timeoutMs = 15000) => {
    if (failure) throw failure;
    await new Promise((r) => setTimeout(r, settleMs));
    const id = ++fenceSeq;
    const seen = new Promise((resolve) => waiting.set(id, resolve));
    await fences.insertOne({ _id: id });
    await Promise.race([seen, new Promise((_, reject) => setTimeout(() => reject(new Error('twinrun: fence timed out')), timeoutMs))]);
    const changes = buffer;
    buffer = [];
    return changes;
  };
  for (let attempt = 1; ; attempt++) {
    try {
      await fence(1000);
      break;
    } catch (error) {
      if (attempt === 10) throw error;
    }
  }
  return {
    fence,
    async close() { await stream.close(); },
  };
}

module.exports = { watchChanges, FENCE_DB };
