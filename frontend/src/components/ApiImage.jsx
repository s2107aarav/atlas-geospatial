import { useMediaUrl } from '../utils/useMediaUrl';

export default function ApiImage({ src, alt, ...props }) {
  const resolved = useMediaUrl(src);
  return <img {...props} src={resolved || undefined} alt={alt} />;
}
