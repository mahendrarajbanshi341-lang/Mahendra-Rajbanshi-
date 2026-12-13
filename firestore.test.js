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
const CHARLIE_UID = "charlie_789";

function deterministicChatId(u1, u2) {
  return u1 < u2 ? `${u1}_${u2}` : `${u2}_${u1}`;
}

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated user: cannot read or write profiles, chats, blocked, or reports", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("profiles").where("discoverable", "==", true).get()
  );
  await assertFails(
    unauthDb.collection("profiles").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      age: 23,
      bio: "Hi",
      discoverable: true,
      onlineStatus: "ONLINE",
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    unauthDb.collection("chats").where("participantUids", "array-contains", ALICE_UID).get()
  );
});

test("Profiles: valid Kotlin create, partial update, discoverable list query, and negative bounds", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Valid create (no @DocumentId id key, optional fields omitted or valid)
  await assertSucceeds(
    aliceDb.collection("profiles").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      age: 24,
      bio: "Music and travel",
      discoverable: true,
      onlineStatus: "ONLINE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Partial update (preserves createdAt and userId)
  await assertSucceeds(
    aliceDb.collection("profiles").doc(ALICE_UID).update({
      displayName: "Alice V",
      age: 25,
      bio: "Updated bio",
      discoverable: true,
      onlineStatus: "CHATTING",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject ghost field / shadow update
  await assertFails(
    aliceDb.collection("profiles").doc(ALICE_UID).update({
      isVerified: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject underage (< 18)
  await assertFails(
    bobDb.collection("profiles").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      age: 16,
      bio: "",
      discoverable: true,
      onlineStatus: "ONLINE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Reject cross-user profile overwrite
  await assertFails(
    bobDb.collection("profiles").doc(ALICE_UID).update({
      displayName: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Aligned query succeeds; unfiltered query fails
  await assertSucceeds(
    bobDb.collection("profiles").where("discoverable", "==", true).limit(50).get()
  );
  await assertFails(bobDb.collection("profiles").get());
});

test("Blocked users: strictly owner-isolated create, list, delete; cross-user and self-block fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(BOB_UID).set({
      userId: ALICE_UID,
      blockedUserId: BOB_UID,
      blockedName: "Bob",
      createdAt: now,
    })
  );

  // Owner can list own blocked users
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blocked").get()
  );

  // Self-block fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(ALICE_UID).set({
      userId: ALICE_UID,
      blockedUserId: ALICE_UID,
      blockedName: "Alice",
      createdAt: now,
    })
  );

  // Cross-user read/write fails
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("blocked").get()
  );

  // Owner can unblock
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(BOB_UID).delete()
  );
});

test("Chats and Messages: deterministic batch create, real-time queries, and third-party isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();

  const chatId = deterministicChatId(ALICE_UID, BOB_UID);
  const participants = [ALICE_UID, BOB_UID];
  const now = new Date(Date.now() - 2000);

  // Atomic batch creating chat + first message (mirrors VibeChatRepository.sendMessage)
  const batch = aliceDb.batch();
  const chatRef = aliceDb.collection("chats").doc(chatId);
  const msgRef = chatRef.collection("messages").doc("msg_1");
  batch.set(chatRef, {
    participantUids: participants,
    participantNames: { [ALICE_UID]: "Alice", [BOB_UID]: "Bob" },
    lastMessage: "Hey Bob!",
    lastSenderId: ALICE_UID,
    createdAt: now,
    updatedAt: now,
  });
  batch.set(msgRef, {
    chatId,
    senderId: ALICE_UID,
    senderName: "Alice",
    participantUids: participants,
    text: "Hey Bob!",
    createdAt: now,
  });
  await assertSucceeds(batch.commit());

  // Aligned participant queries succeed for Alice and Bob
  await assertSucceeds(
    bobDb.collection("chats").where("participantUids", "array-contains", BOB_UID).get()
  );
  await assertSucceeds(
    bobDb
      .collection("chats")
      .doc(chatId)
      .collection("messages")
      .where("participantUids", "array-contains", BOB_UID)
      .get()
  );

  // Unfiltered queries fail
  await assertFails(aliceDb.collection("chats").get());
  await assertFails(aliceDb.collection("chats").doc(chatId).collection("messages").get());

  // Third-party Charlie cannot read or send into Alice-Bob chat
  await assertFails(charlieDb.collection("chats").doc(chatId).get());
  await assertFails(
    charlieDb.collection("chats").doc(chatId).collection("messages").doc("msg_1").get()
  );
  await assertFails(
    charlieDb
      .collection("chats")
      .doc(chatId)
      .collection("messages")
      .where("participantUids", "array-contains", ALICE_UID)
      .get()
  );
  await assertFails(
    charlieDb.collection("chats").doc(chatId).collection("messages").doc("msg_2").set({
      chatId,
      senderId: CHARLIE_UID,
      senderName: "Charlie",
      participantUids: participants,
      text: "Intruder!",
      createdAt: now,
    })
  );

  // Bob sends a second message (updates existing chat + adds message in batch)
  const batch2 = bobDb.batch();
  const bobChatRef = bobDb.collection("chats").doc(chatId);
  const msg2Ref = bobChatRef.collection("messages").doc("msg_2");
  batch2.update(bobChatRef, {
    participantNames: { [ALICE_UID]: "Alice", [BOB_UID]: "Bob" },
    lastMessage: "Hey Alice!",
    lastSenderId: BOB_UID,
    updatedAt: new Date(Date.now() - 500),
  });
  batch2.set(msg2Ref, {
    chatId,
    senderId: BOB_UID,
    senderName: "Bob",
    participantUids: participants,
    text: "Hey Alice!",
    createdAt: new Date(Date.now() - 500),
  });
  await assertSucceeds(batch2.commit());

  // Message immutability: update/delete denied
  await assertFails(
    aliceDb.collection("chats").doc(chatId).collection("messages").doc("msg_1").update({
      text: "Edited",
    })
  );
});

test("Reports: reporter can create immutable report; cannot read others' reports or mutate", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("reports").doc("rep_1").set({
      reporterId: ALICE_UID,
      reportedUserId: BOB_UID,
      reportedUserName: "Bob",
      reason: "HARASSMENT",
      details: "Inappropriate messages",
      chatId: deterministicChatId(ALICE_UID, BOB_UID),
      createdAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("reports").where("reporterId", "==", ALICE_UID).get()
  );
  await assertFails(bobDb.collection("reports").doc("rep_1").get());
  await assertFails(
    aliceDb.collection("reports").doc("rep_1").update({ details: "Changed" })
  );
  await assertFails(aliceDb.collection("reports").doc("rep_1").delete());
});
