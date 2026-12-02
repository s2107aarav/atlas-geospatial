import { useEffect, useCallback, useRef } from 'react';
import { apiClient as axios } from '../http';
import ExecutionPipeline from './ExecutionPipeline';
import MapResults from './MapResults';
import ErrorBoundary from './ErrorBoundary';

const API_BASE = import.meta.env.VITE_API_URL || '/api/v1/intelligence';

export default function JobRunner({ job, isActive, updateJob }) {
  const uploadInitiated = useRef(false);
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  // GeoTIFF is not browser-displayable; use the worker's actual RGB preview.
  const queryImgSrc = job.taskId ? `${API_BASE}/query-image/${encodeURIComponent(job.taskId)}` : null;

  // 1. Handle Upload if status is UPLOADING
  useEffect(() => {
    if (job.status === 'UPLOADING' && job.file && !uploadInitiated.current) {
      uploadInitiated.current = true;
      const doUpload = async () => {
        updateJob(job.id, { events: [{status: 'UPLOADING', name: 'Secure Transfer', desc: 'Transferring raw payload to ingestion node'}] });

        const formData = new FormData();
        formData.append('file', job.file);
        if (job.taskId) {
            formData.append('taskId', job.taskId);
        }
        formData.append('topK', job.params.topK);
        formData.append('threshold', job.params.threshold);
        formData.append('searchMode', job.params.searchMode);
        formData.append('vitWeight', job.params.vitWeight);
        formData.append('ndviWeight', job.params.ndviWeight);
        formData.append('ndwiWeight', job.params.ndwiWeight);
        formData.append('brightnessWeight', job.params.brightnessWeight);
        if (job.params.terrainClass) {
            formData.append('terrainClass', job.params.terrainClass);
        }
        if (job.params.bounds) {
            formData.append('minLat', job.params.bounds[0]);
            formData.append('maxLat', job.params.bounds[1]);
            formData.append('minLon', job.params.bounds[2]);
            formData.append('maxLon', job.params.bounds[3]);
        }

        try {
          const response = await axios.post(`${API_BASE}/upload`, formData, {
            headers: { 'Content-Type': 'multipart/form-data' }
          });

          if (response.status === 202 && mounted.current) {
            // Already has taskId pre-generated and stored in job state
          }
        } catch (err) {
          if (mounted.current) {
            updateJob(job.id, {
              status: 'ERROR',
              visualStatus: 'ERROR',
              endTime: Date.now(),
              errorMsg: typeof err.response?.data === 'string' ? err.response.data : (err.response?.data?.error || err.response?.data?.message || err.message || "Upload failed")
            });
          }
        }
      };
      doUpload();
    }
  }, [job.status, job.file, job.id, job.params.bounds, job.params.brightnessWeight, job.params.ndviWeight, job.params.ndwiWeight, job.params.searchMode, job.params.terrainClass, job.params.threshold, job.params.topK, job.params.vitWeight, job.taskId, updateJob]); // One-shot upload: the uploadInitiated guard above makes re-runs no-ops

  useEffect(() => {
    if (!job.taskId || ['COMPLETED', 'ERROR', 'FAILED'].includes(job.status)) return;
    let cancelled = false;
    let inFlight = false;
    const sync = async () => {
      if (inFlight) return;
      inFlight = true;
      try {
        const { data } = await axios.get(`${API_BASE}/mission/${encodeURIComponent(job.taskId)}`, { timeout: 10000 });
        if (cancelled || !data?.status) return;
        const failed = ['FAILED', 'ERROR'].includes(data.status);
        const complete = data.status === 'COMPLETED';
        updateJob(job.id, current => {
          if (['COMPLETED', 'ERROR'].includes(current.status)) return {};
          return {
            status: failed ? 'ERROR' : data.status,
            ...(complete ? { results: data.results || [], queryStats: data.queryStats || null, endTime: Date.now() } : {}),
            ...(failed ? { visualStatus: 'ERROR', errorMsg: data.error || 'Analysis failed', endTime: Date.now() } : {}),
          };
        });
      } catch { /* A transient probe failure must not overwrite pipeline state. */ }
      finally { inFlight = false; }
    };
    const timer = setInterval(sync, 5000);
    return () => { cancelled = true; clearInterval(timer); };
  }, [job.id, job.taskId, job.file, job.status, updateJob]);

  const handleVisualCompletion = useCallback(() => {
    if (job.visualStatus !== 'COMPLETED') {
        updateJob(job.id, { visualStatus: 'COMPLETED' });
    }
  }, [job.id, job.visualStatus, updateJob]);

  return (
    <div className={`w-full flex flex-col items-center ${isActive ? '' : 'hidden'}`}>
      {job.status === 'ERROR' && (
        <div className="glass-panel border-tactical-danger/50 max-w-2xl w-full p-4 text-center mt-4 rounded">
          <h3 className="text-tactical-danger font-mono font-bold">Analysis could not be completed</h3>
          <p className="text-tactical-danger/80 font-mono text-sm">{job.errorMsg}</p>
        </div>
      )}

      {job.status !== 'IDLE' && job.status !== 'ERROR' && (
        <div className="w-full">
          <ExecutionPipeline
              events={job.events}
              currentStatus={job.status}
              errorMsg={job.errorMsg}
              startTime={job.startTime}
              endTime={job.endTime}
              onVisualCompletion={handleVisualCompletion}
          />
        </div>
      )}

      {(job.status === 'COMPLETED' || job.visualStatus === 'COMPLETED') && isActive && (
        <div className="w-full flex flex-col items-center mt-4">
          <ErrorBoundary fallback={
            <div className="text-[11px] text-red-300 bg-red-500/10 border border-red-500/30 rounded p-3 font-mono">
              Map panel crashed (usually WebGL unavailable). Results are intact — try a browser with hardware acceleration.
            </div>
          }>
          <MapResults
              results={job.results}
              queryStats={job.queryStats}
              isActive={isActive}
              taskId={job.taskId}
              queryImgSrc={queryImgSrc}
          />
          </ErrorBoundary>
        </div>
      )}
    </div>
  );
}
