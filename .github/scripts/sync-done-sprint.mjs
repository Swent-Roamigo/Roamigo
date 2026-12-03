import { sprintNumber, sprintsOn, teamDate } from "./done-sprint.mjs";
import { graphqlClient, owner, projectNumber, repo } from "./github-api.mjs";

const issueNumber = Number(process.env.ISSUE_NUMBER);
const eventClosedAt = process.env.ISSUE_CLOSED_AT;
const token = process.env.GH_TOKEN;

if (!Number.isInteger(issueNumber) || !eventClosedAt || !token) {
  throw new Error("Missing issue number, closure time, or GitHub App token.");
}

const api = graphqlClient(token);

const boardAndIssue = await api(`
  query($owner: String!, $projectNumber: Int!, $repo: String!, $issueNumber: Int!) {
    organization(login: $owner) {
      projectV2(number: $projectNumber) {
        id
        fields(first: 100) {
          nodes {
            ... on ProjectV2IterationField {
              id
              name
              configuration {
                iterations { id title startDate duration }
                completedIterations { id title startDate duration }
              }
            }
            ... on ProjectV2SingleSelectField {
              id
              name
              options { id name }
            }
          }
        }
      }
      repository(name: $repo) {
        issue(number: $issueNumber) {
          state
          stateReason
          closedAt
          projectItems(first: 100) {
            nodes {
              id
              project { id }
            }
          }
        }
      }
    }
  }
`, { owner, projectNumber, repo, issueNumber });

const project = boardAndIssue.organization?.projectV2;
const issue = boardAndIssue.organization?.repository?.issue;
if (!project || !issue) throw new Error("Could not find organization project 1 or the issue.");
if (issue.state !== "CLOSED" || new Date(issue.closedAt).getTime() !== new Date(eventClosedAt).getTime()) {
  console.log("Issue is no longer in the state represented by this close event; skipping.");
  process.exit(0);
}

const item = issue.projectItems.nodes.find((candidate) => candidate.project.id === project.id);
if (!item) {
  console.log("Issue is not on organization project 1; skipping.");
  process.exit(0);
}

const fields = project.fields.nodes;
const sprintField = fields.find((field) => field.name === "Sprint" && field.configuration);
const statusField = fields.find((field) => field.name === "Status" && field.options);
if (!sprintField || !statusField) throw new Error("Project is missing the Sprint iteration or Status field.");

const allIterations = [
  ...sprintField.configuration.completedIterations,
  ...sprintField.configuration.iterations,
];
const iterationsByDate = sprintsOn(allIterations, teamDate(eventClosedAt));

if (iterationsByDate.length !== 1) {
  throw new Error(`Expected one sprint for closure date ${eventClosedAt}, found ${iterationsByDate.length}.`);
}
const sprint = iterationsByDate[0];
const doneSprintNumber = sprintNumber(sprint.title);
const doneStatus = `Done in S${doneSprintNumber}`;
const doneOption = statusField.options.find((option) => option.name === doneStatus);
if (!doneOption) throw new Error(`Status option "${doneStatus}" does not exist.`);

await api(`
  mutation(
    $projectId: ID!
    $itemId: ID!
    $sprintFieldId: ID!
    $sprintValue: ProjectV2FieldValue!
    $statusFieldId: ID!
    $statusValue: ProjectV2FieldValue!
  ) {
    updateSprint: updateProjectV2ItemFieldValue(input: {
      projectId: $projectId
      itemId: $itemId
      fieldId: $sprintFieldId
      value: $sprintValue
    }) { projectV2Item { id } }
    updateDoneStatus: updateProjectV2ItemFieldValue(input: {
      projectId: $projectId
      itemId: $itemId
      fieldId: $statusFieldId
      value: $statusValue
    }) { projectV2Item { id } }
  }
`, {
  projectId: project.id,
  itemId: item.id,
  sprintFieldId: sprintField.id,
  sprintValue: { iterationId: sprint.id },
  statusFieldId: statusField.id,
  statusValue: { singleSelectOptionId: doneOption.id },
});
console.log(`Updated issue #${issueNumber}: Sprint ${doneSprintNumber}, ${doneStatus}.`);
