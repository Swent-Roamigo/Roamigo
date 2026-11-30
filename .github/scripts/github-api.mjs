// AI assistance was used for implementation support.

// GitHub Actions sets GITHUB_REPOSITORY to "<owner>/<repo>" for the running workflow.
const [repositoryOwner, repositoryName] = (process.env.GITHUB_REPOSITORY ?? "").split("/");
if (!repositoryOwner || !repositoryName) throw new Error("GITHUB_REPOSITORY must be set to <owner>/<repo>.");

/** Organization that owns the repository and the Scrum board. */
export const owner = repositoryOwner;

/** Repository the workflow runs in. */
export const repo = repositoryName;

/** Number of the organization Scrum board. */
export const projectNumber = 1;

/** GraphQL client authenticated with `token` that throws on HTTP or GraphQL errors. */
export function graphqlClient(token, fetchImpl = fetch) {
  return async (query, variables = {}) => {
    const response = await fetchImpl("https://api.github.com/graphql", {
      method: "POST",
      headers: {
        authorization: `Bearer ${token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ query, variables }),
    });
    const body = await response.json();
    if (!response.ok || body.errors?.length) {
      throw new Error(`GitHub GraphQL request failed: ${JSON.stringify(body.errors ?? body)}`);
    }
    return body.data;
  };
}
