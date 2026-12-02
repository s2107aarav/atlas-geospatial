import { ChevronRight } from '../icons';
import './TimeSlider.css';

export default function TimeSlider({ years = [], year, onSelect }) {
  if (years.length === 0) return null;

  const selectedIndex = years.indexOf(year);
  const previousYear = years[selectedIndex - 1];
  const nextYear = selectedIndex >= 0 ? years[selectedIndex + 1] : undefined;

  return (
    <div className="atlas-year-selector" role="group" aria-label="Basemap year">
      <div className="atlas-year-options">
        {years.map(option => (
          <button
            key={option}
            type="button"
            aria-pressed={option === year}
            onClick={() => onSelect(option)}
          >
            {option}
          </button>
        ))}
      </div>
      <div className="atlas-year-navigation">
        <button
          type="button"
          aria-label="Previous year"
          disabled={previousYear === undefined}
          onClick={() => onSelect(previousYear)}
        >
          <ChevronRight size={16} aria-hidden="true" />
        </button>
        <button
          type="button"
          aria-label="Next year"
          disabled={nextYear === undefined}
          onClick={() => onSelect(nextYear)}
        >
          <ChevronRight size={16} aria-hidden="true" />
        </button>
      </div>
    </div>
  );
}
