const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validChatPayload(userId, overrides = {}) {
  const now = new Date(Date.now() - 1000);
  const ms = Date.now() - 1000;
  return {
    userId,
    title: "Test Chat",
    clientCreatedMs: ms,
    clientUpdatedMs: ms,
    messages: [
      {
        id: "m1",
        role: "user",
        t: ms,
        content: "hello base",
      },
    ],
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read, list, create, or delete chats", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const ref = unauthDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat1");
  await assertFails(ref.get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(ref.set(validChatPayload(ALICE_UID)));
  await assertFails(ref.delete());
});

test("Owner can create, read, list, partially update, and delete own chat", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("chats");
  const ref = col.doc("chat_abc123");

  // Empty list allowed
  await assertSucceeds(col.get());

  // Create with Kotlin-aligned payload (no document id key)
  await assertSucceeds(ref.set(validChatPayload(ALICE_UID)));

  // Read & list
  await assertSucceeds(ref.get());
  await assertSucceeds(col.get());

  // Partial update keeping createdAt, userId, clientCreatedMs immutable
  await assertSucceeds(
    ref.update({
      title: "Renamed Chat",
      clientUpdatedMs: Date.now(),
      messages: [
        { id: "m1", role: "user", t: Date.now() - 500, content: "hello" },
        { id: "m2", role: "assistant", t: Date.now(), content: "hi" },
      ],
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Delete own chat
  await assertSucceeds(ref.delete());
});

test("Cross-user access is denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("chats")
      .doc("bobchat1")
      .set(validChatPayload(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobRef = aliceDb.collection("users").doc(BOB_UID).collection("chats").doc("bobchat1");
  await assertFails(bobRef.get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("chats").get());
  await assertFails(bobRef.update({ title: "Hijacked", updatedAt: new Date(Date.now() - 500) }));
  await assertFails(bobRef.delete());
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("chats")
      .doc("spoof1")
      .set(validChatPayload(BOB_UID))
  );
});

test("Schema validation rejects extra fields, future timestamps, oversized title, and immutable edits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("chats");

  // Extra @DocumentId 'id' field rejected
  await assertFails(col.doc("bad_id_field").set(validChatPayload(ALICE_UID, { id: "bad_id_field" })));

  // Ghost field rejected
  await assertFails(col.doc("bad_ghost").set(validChatPayload(ALICE_UID, { isAdmin: true })));

  // Oversized title rejected (> 200 chars)
  await assertFails(col.doc("bad_title").set(validChatPayload(ALICE_UID, { title: "a".repeat(201) })));

  // Future timestamp rejected
  await assertFails(
    col.doc("bad_time").set(validChatPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) }))
  );

  // Invalid doc ID rejected
  await assertFails(col.doc("bad.id.with.dots").set(validChatPayload(ALICE_UID)));

  // Valid doc then immutable field mutation rejected
  const ref = col.doc("imm1");
  await assertSucceeds(ref.set(validChatPayload(ALICE_UID)));
  await assertFails(
    ref.update({
      clientCreatedMs: 1,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    ref.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    ref.update({
      userId: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Default deny blocks unrelated paths", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("chats").doc("x").get());
  await assertFails(aliceDb.collection("users").doc(ALICE_UID).get());
});
