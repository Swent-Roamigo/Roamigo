// AI assistance was used for implementation support.

// Accepts "Sprint 3", "S3" and "3".
const sprintTitlePattern = /^(?:Sprint\s*)?S?(\d+)$/i;

// The team works in Lausanne, so an issue closed late in the evening belongs to that local day.
const teamDateFormat = new Intl.DateTimeFormat("en", {
  timeZone: "Europe/Zurich",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
});

/** Sprint number in an iteration title such as "Sprint 3" or "S3", or null for other titles. */
export function sprintNumber(title) {
  return title.match(sprintTitlePattern)?.[1] ?? null;
}

/** Team-local calendar day ("YYYY-MM-DD") of an ISO timestamp. */
export function teamDate(timestamp) {
  const parts = teamDateFormat.formatToParts(new Date(timestamp));
  const part = (type) => parts.find((candidate) => candidate.type === type).value;
  return `${part("year")}-${part("month")}-${part("day")}`;
}

/** First day ("YYYY-MM-DD") after an iteration that starts on `startDate` and lasts `duration` days. */
export function iterationEndExclusive({ startDate, duration }) {
  const day = new Date(`${startDate}T00:00:00Z`);
  day.setUTCDate(day.getUTCDate() + duration);
  return day.toISOString().slice(0, 10);
}

/** Sprint iterations whose days include `date` ("YYYY-MM-DD"); other iterations are ignored. */
export function sprintsOn(iterations, date) {
  return iterations.filter((iteration) =>
    sprintNumber(iteration.title) !== null
      && iteration.startDate <= date
      && date < iterationEndExclusive(iteration));
}
