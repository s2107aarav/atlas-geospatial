import { useEffect, useState } from 'react';
import { apiFetch, isApiUrl } from '../http';

// Private image routes need the same authorization as JSON requests. Object
// URLs keep the key out of image URLs, exports, logs, and browser history.
export function useMediaUrl(src) {
  const protectedRoute = Boolean(src && isApiUrl(src));
  const [loaded, setLoaded] = useState(null);
  useEffect(() => {
    if (!protectedRoute) return;
    const controller = new AbortController();
    let objectUrl;
    apiFetch(src, { signal: controller.signal })
      .then(response => {
        if (!response.ok) throw new Error('Image unavailable');
        return response.blob();
      })
      .then(blob => {
        if (controller.signal.aborted) return;
        objectUrl = URL.createObjectURL(blob);
        setLoaded({ src, url: objectUrl });
      })
      .catch(() => { /* The media component displays its empty/error state. */ });
    return () => {
      controller.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [src, protectedRoute]);
  return protectedRoute ? (loaded?.src === src ? loaded.url : undefined) : src;
}
