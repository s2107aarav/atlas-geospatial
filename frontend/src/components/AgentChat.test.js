import { describe, it, expect } from 'vitest';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import AgentChat from './AgentChat.jsx';

describe('AgentChat', () => {
  it('labels ORBITAL_SEARCH dispatch clearly as a sample EuroSAT GeoTIFF query', () => {
    const html = renderToStaticMarkup(
      React.createElement(AgentChat, {
        initialOpen: true,
        initialMessages: [
          {
            id: 'agent-1',
            role: 'agent',
            data: {
              intent: 'ORBITAL_SEARCH',
              title: 'Forest search',
              terrainClass: 'Forest',
              locationName: 'Germany',
              searchMode: 'HYBRID',
              topK: 5,
            },
          },
        ],
      })
    );

    expect(html).toContain('Run sample EuroSAT query (Forest_1.tif)');
    expect(html).toContain('not live orbital acquisition');
    expect(html).not.toContain('Search map for Forest');
  });

  it('guards against unmapped terrainClass without rendering a broken launch button', () => {
    const html = renderToStaticMarkup(
      React.createElement(AgentChat, {
        initialOpen: true,
        initialMessages: [
          {
            id: 'agent-2',
            role: 'agent',
            data: {
              intent: 'ORBITAL_SEARCH',
              title: 'Unmapped search',
              terrainClass: 'Glacier',
              searchMode: 'HYBRID',
              topK: 5,
            },
          },
        ],
      })
    );

    expect(html).not.toContain('Run sample EuroSAT query');
    expect(html).not.toContain('Search map for');
  });
});
