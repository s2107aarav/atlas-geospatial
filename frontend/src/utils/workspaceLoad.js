// Resolve independent workspace sections without letting one unavailable or
// malformed response erase valid sections. Superseded requests return no data.
export async function loadWorkspacePanes(panes, isCurrent) {
  const outcomes = await Promise.allSettled(panes.map(pane => pane.load()));
  if (!isCurrent()) return null;
  return outcomes.map((outcome, index) => {
    const pane = panes[index];
    try {
      if (outcome.status === 'rejected') throw outcome.reason;
      return { name: pane.name, available: true, value: pane.unpack(outcome.value) };
    } catch {
      return { name: pane.name, available: false, value: pane.fallback };
    }
  });
}
