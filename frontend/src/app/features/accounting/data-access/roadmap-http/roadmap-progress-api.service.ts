/**
 * Progress path of the Roadmap microservice, relative to `environment.apiUrl`
 * (gateway prefix `/api/roadmap`, without a version segment).
 *
 * The accounting page does not read the progress any more: the XP and the level come from
 * `/students/me/level` (`StudentProgressService`, which owns the PAR-09 curve) and the XP
 * movements from `RoadmapXpApiService`. The path stays here because the dashboard reads it, so
 * a change of that contract is still fixed in one place.
 */
export const roadmapProgressEndpoint = (courseId: string, studentId: string): string =>
  `/roadmap/courses/${encodeURIComponent(courseId)}/students/${encodeURIComponent(studentId)}/progress`;
