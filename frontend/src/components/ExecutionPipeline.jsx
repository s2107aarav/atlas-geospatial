import { useState, useEffect, useMemo, useRef } from 'react';
import { Terminal, CheckCircle2, CircleDashed, Loader2, AlertCircle } from 'lucide-react';

const pipelineSchema = [
  { id: 'UPLOADING', name: 'SECURE_TRANSFER' },
  { id: 'AMQP_ROUTING', name: 'AMQP_QUEUE_ROUTING' },
  { id: 'OPTICAL_INGESTION', name: 'OPTICAL_INGESTION' },
  { id: 'PATCH_EMBEDDING', name: 'PRITHVI_PATCH_EMBEDDING' },
  { id: 'TRANSFORMER_FORWARD', name: 'PRITHVI_TRANSFORMER_FORWARD' },
  { id: 'MEAN_POOLING', name: 'MEAN_POOLING_AND_L2_NORMALIZATION' },
  { id: 'ATTENTION_HEATMAP', name: 'PRITHVI_EXPLAINABILITY' },
  { id: 'HNSW_GREEDY_SEARCH', name: 'HNSW_GRAPH_ROUTING' },
  { id: 'COSINE_SIMILARITY', name: 'VECTOR_COSINE_DISTANCE' },
  { id: 'COMPLETED', name: 'INTELLIGENCE_AGGREGATED' }
];

export default function ExecutionPipeline({ events, currentStatus, onVisualCompletion, startTime, endTime }) {
  const terminalRef = useRef(null);
  const leftPaneRef = useRef(null);

  const [selectedStep, setSelectedStep] = useState(null);

  // Derived from events: the latest event drives the visible step; with 0-1
  // events there is nothing to advance to, so the first step stays visible.
  const displayIndex = events.length <= 1 ? 0 : events.length - 1;

  const displayedEvents = events.slice(0, displayIndex + 1);
  const lastEvent = displayedEvents.length > 0 ? displayedEvents[displayedEvents.length - 1] : null;
  const activeId = lastEvent ? lastEvent.status : 'UPLOADING';

  const activeIndex = pipelineSchema.findIndex(s => s.id === activeId);
  const currentStep = pipelineSchema[activeIndex] || pipelineSchema[0];

  const isActuallyDone = currentStatus === 'COMPLETED' || currentStatus === 'ERROR';
  const visualStatus = isActuallyDone ? currentStatus : 'PROCESSING';

  // Logs are derived from events (plus a terminal halt entry while ERROR),
  // so no effect is needed to keep them in sync.
  const baseLogs = useMemo(() => events
    .filter(event => event?.desc || event?.name)
    .map(event => ({
      time: event.time || new Date().toISOString(),
      stepId: event.status,
      stepName: event.name || event.status,
      level: event.status === 'ERROR' ? 'FATAL' : 'INFO',
      message: event.desc || event.name
    })), [events]);
  const errorLog = useMemo(() => {
    if (visualStatus !== 'ERROR') return null;
    const now = new Date();
    const timeStr = `${now.getHours().toString().padStart(2, '0')}:${now.getMinutes().toString().padStart(2, '0')}:${now.getSeconds().toString().padStart(2, '0')}.${now.getMilliseconds().toString().padStart(3, '0')}`;
    return { time: timeStr, stepId: currentStep.id, stepName: currentStep.name, level: "FATAL", message: "Execution halted due to systemic anomaly." };
  }, [visualStatus, currentStep]);
  const logs = useMemo(() => (errorLog ? [...baseLogs, errorLog] : baseLogs), [baseLogs, errorLog]);

  useEffect(() => {
    if ((visualStatus === 'COMPLETED' || visualStatus === 'ERROR') && onVisualCompletion) {
      onVisualCompletion();
    }
  }, [visualStatus, onVisualCompletion]);

  useEffect(() => {
     if (terminalRef.current) {
        terminalRef.current.scrollTop = terminalRef.current.scrollHeight;
     }
  }, [logs, selectedStep]);

  useEffect(() => {
      if (leftPaneRef.current && activeIndex >= 0) {
          const activeEl = leftPaneRef.current.children[activeIndex];
          if (activeEl) {
              activeEl.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
          }
      }
  }, [activeIndex]);

  const filteredLogs = selectedStep ? logs.filter(l => l.stepId === selectedStep) : logs;

  return (
    <div className="w-full max-w-5xl mx-auto rounded border border-tactical-border bg-tactical-panel flex flex-col h-[550px] overflow-hidden">

      <div className="flex justify-between items-center px-4 py-2.5 border-b border-tactical-border">
        <div className="flex gap-2 items-center">
          <Terminal className="w-4 h-4 text-tactical-accent" aria-hidden="true" />
          <span className="text-[13px] font-semibold text-tactical-text">
            Pipeline run
          </span>
        </div>
        <div className="flex gap-2 items-center">
          {endTime && startTime && (
            <span className="text-tactical-muted text-xs">
              {(endTime - startTime)} ms
            </span>
          )}
          <span className={`text-[11px] px-2 py-0.5 rounded border ${
            visualStatus === 'ERROR'
              ? 'border-tactical-danger/50 text-tactical-danger'
              : visualStatus === 'COMPLETED'
                ? 'border-tactical-success/50 text-tactical-success'
                : 'border-tactical-border text-tactical-muted'
          }`}>
            {visualStatus === 'ERROR' ? 'Failed' : visualStatus === 'COMPLETED' ? 'Done' : 'Running'}
          </span>
        </div>
      </div>

      <div className="flex flex-row flex-grow overflow-hidden">

        <div ref={leftPaneRef} className="w-[35%] overflow-y-auto p-2 space-y-0.5 border-r border-tactical-border">
            {pipelineSchema.map((step, idx) => {
                const isCompleted = idx < activeIndex || visualStatus === 'COMPLETED';
                const isActive = idx === activeIndex && visualStatus === 'PROCESSING';
                const isPending = idx > activeIndex;
                const isError = idx === activeIndex && visualStatus === 'ERROR';
                const isSelected = selectedStep === step.id;

                let stateClass = "text-tactical-muted opacity-70 border-transparent";
                if (isActive) stateClass = "text-tactical-text border-tactical-accent bg-tactical-accent/10";
                if (isCompleted) stateClass = "text-tactical-muted border-transparent";
                if (isError) stateClass = "text-tactical-danger border-tactical-danger/50 bg-tactical-danger/5";

                return (
                    <button
                        key={step.id}
                        onClick={() => setSelectedStep(isSelected ? null : step.id)}
                        aria-pressed={isSelected}
                        className={`w-full p-2 rounded border flex items-center cursor-pointer text-left ${stateClass} ${isSelected ? 'ring-1 ring-tactical-accent' : ''}`}
                    >
                        <div className="mr-2.5 flex-shrink-0">
                            {isCompleted && !isError && <CheckCircle2 className="w-4 h-4 text-tactical-success" />}
                            {isActive && <Loader2 className="w-4 h-4 text-tactical-accent animate-spin" />}
                            {isError && <AlertCircle className="w-4 h-4 text-tactical-danger" />}
                            {isPending && <CircleDashed className="w-4 h-4 opacity-50" />}
                        </div>
                        <div className="flex flex-col overflow-hidden min-w-0">
                            <span className="text-xs truncate">
                                {step.name.replace(/_/g, ' ').toLowerCase()}
                            </span>
                            {isActive && <span className="text-[11px] text-tactical-muted mt-0.5">Running…</span>}
                        </div>
                    </button>
                );
            })}
        </div>

        <div className="w-[65%] flex flex-col min-w-0">
            {selectedStep && (
                <div className="px-4 py-2 flex justify-between items-center text-xs border-b border-tactical-border">
                    <span className="text-tactical-accent">Filtered: {selectedStep}</span>
                    <button onClick={() => setSelectedStep(null)} className="text-tactical-muted hover:text-tactical-text">Clear filter ✕</button>
                </div>
            )}

            <div
                ref={terminalRef}
                className={`flex-grow p-4 overflow-y-auto text-xs leading-relaxed ${selectedStep ? 'mt-0' : ''}`}
            >
                {!selectedStep && (
                    <div className="mb-4 text-tactical-muted">
                    # Retrieval run log.<br/>
                    # Waiting for pipeline events from the backend...<br/>
                    <br/>
                    </div>
                )}

                {filteredLogs.map((log, i) => {
                    let levelColor = "text-tactical-accent"; // INFO
                    if (log.level === 'TRACE') levelColor = "text-tactical-muted";
                    if (log.level === 'WARN') levelColor = "text-tactical-warning";
                    if (log.level === 'FATAL') levelColor = "text-tactical-danger";

                    return (
                        <div key={i} className="mb-1 font-mono flex px-1 py-0.5 rounded">
                            <span className="text-tactical-muted mr-3 shrink-0">[{log.time}]</span>
                            <span className={`${levelColor} font-semibold mr-3 shrink-0 w-12`}>[{log.level}]</span>
                            <span className="text-tactical-muted mr-3 shrink-0 max-w-[9rem] truncate hidden lg:inline">[{log.stepName}]</span>
                            <span className={`text-tactical-text min-w-0 flex-1 break-words ${log.level === 'FATAL' ? 'font-semibold' : ''}`}>
                                {log.message}
                            </span>
                        </div>
                    );
                })}
                {visualStatus === 'PROCESSING' && !selectedStep && (
                    <div className="mt-2 text-tactical-muted text-xs" role="status">Running…</div>
                )}
                {filteredLogs.length === 0 && selectedStep && (
                    <div className="flex h-full items-center justify-center italic text-tactical-muted">
                        No logs recorded for this stage yet.
                    </div>
                )}
            </div>
        </div>

      </div>

    </div>
  );
}
