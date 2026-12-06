const eventLimit = 100;

export function createStore() {
  const tools = new Map();
  const recentEvents = [];

  return {
    update(status) {
      tools.set(status.tool, status);
      const event = { type: "state_update", ...status };
      recentEvents.push(event);
      if (recentEvents.length > eventLimit) recentEvents.shift();
      return event;
    },
    snapshot(subscribedTools = null) {
      if (subscribedTools === null) return Object.fromEntries(tools);
      return Object.fromEntries([...tools].filter(([tool]) => subscribedTools.has(tool)));
    },
    recentEvents() {
      return [...recentEvents];
    },
  };
}
