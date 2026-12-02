import { Loader2, CheckCircle2, XCircle, CircleDashed, Plus } from '../icons';

export default function JobSidebar({ jobs, activeJobId, setActiveJobId, onNewUplink }) {
  return <section className="analysis-sessions" aria-label="Analysis sessions">
    <div className="sessions-heading"><span>YOUR ANALYSES</span><small>{jobs.length} {jobs.length === 1 ? 'scene' : 'scenes'}</small><button onClick={onNewUplink}><Plus size={13}/> New scene</button></div>
    <div className="session-list" role="group" aria-label="Upload sessions">
      {jobs.map(job => {
        const status = job.status === 'ERROR' || job.status === 'FAILED' ? 'ERROR' : job.status === 'COMPLETED' ? 'COMPLETED' : job.visualStatus || job.status || 'IDLE';
        const running = !['IDLE', 'ERROR', 'COMPLETED'].includes(status);
        const Icon = status === 'ERROR' ? XCircle : status === 'COMPLETED' ? CheckCircle2 : running ? Loader2 : CircleDashed;
        return <button key={job.id} onClick={() => setActiveJobId(job.id)} aria-pressed={job.id === activeJobId} className={`session-tab ${job.id === activeJobId ? 'selected' : ''}`}><Icon size={14} className={`${running ? 'animate-spin' : ''} ${status === 'ERROR' ? 'text-tactical-danger' : status === 'COMPLETED' ? 'text-tactical-success' : ''}`}/><span><strong>{job.filename || 'Untitled scene'}</strong><small>{status === 'ERROR' ? 'Analysis failed' : status === 'COMPLETED' ? 'Results ready' : status.toLowerCase().replaceAll('_', ' ')}</small></span></button>;
      })}
    </div>
  </section>;
}
