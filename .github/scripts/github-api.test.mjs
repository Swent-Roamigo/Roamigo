// AI assistance was used for implementation support.
import assert from "node:assert/strict";
import { test } from "node:test";

process.env.GITHUB_REPOSITORY = "Swent-Roamigo/Roamigo";
const { graphqlClient } = await import("./github-api.mjs");

const respond = (status, text) => async () => ({
  status,
  ok: status >= 200 && status < 300,
  text: async () => text,
});

test("graphqlClient returns the data of a successful response", async () => {
  const api = graphqlClient("token", respond(200, JSON.stringify({ data: { viewer: { login: "bot" } } })));

  assert.deepEqual(await api("query { viewer { login } }"), { viewer: { login: "bot" } });
});

test("graphqlClient reports the status and body of a non-JSON error", async () => {
  const api = graphqlClient("token", respond(502, "<html>Bad Gateway</html>"));

  await assert.rejects(api("query { viewer { login } }"), /502 <html>Bad Gateway<\/html>/);
});

test("graphqlClient reports GraphQL errors of a successful response", async () => {
  const api = graphqlClient("token", respond(200, JSON.stringify({ errors: [{ message: "Field missing" }] })));

  await assert.rejects(api("query { viewer { login } }"), /Field missing/);
});
