import React from 'react';

export default class ErrorBoundary extends React.Component {
  constructor(props) {
    super(props);
    this.state = { hasError: false, error: null, errorInfo: null };
  }

  static getDerivedStateFromError(error) {
    return { hasError: true, error };
  }

  componentDidCatch(error, errorInfo) {
    // Diagnostics stay in the console. Users get a flat message + reload;
    // component stacks never render into the page (info hygiene).
    console.error('React error boundary caught:', error, errorInfo?.componentStack);
    this.setState({ errorInfo: null });
  }

  render() {
    if (this.state.hasError) {
      // Per-panel use passes a compact fallback; the top-level boundary keeps
      // the flat crash card below.
      if (this.props.fallback) return this.props.fallback;
      return (
        <div style={{ padding: '40px', fontFamily: 'sans-serif', maxWidth: '640px', margin: '40px auto' }}>
          <h1 style={{ fontSize: '16px', marginBottom: '8px' }}>Something went wrong</h1>
          <p style={{ fontSize: '13px', color: '#5f6b7c', marginBottom: '16px' }}>
            {this.state.error ? String(this.state.error.message || this.state.error) : 'The interface hit an unexpected error.'}
            {' '}Reloading usually recovers; details were logged to the console.
          </p>
          <button
            onClick={() => window.location.reload()}
            style={{ padding: '8px 16px', cursor: 'pointer' }}
          >
            Reload page
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}
