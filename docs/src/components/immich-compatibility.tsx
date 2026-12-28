import React from 'react';
import releases from '../data/immich-compatibility.json';

/** Which Immich databases each published Gallery release opens. Data: .github/scripts/immich-compatibility.mjs */
export default function ImmichCompatibility(): JSX.Element {
  return (
    <table>
      <thead>
        <tr>
          <th>Gallery release</th>
          <th>Opens databases from</th>
          <th>Built on</th>
        </tr>
      </thead>
      <tbody>
        {releases.map(({ gallery, prerelease, base, newestImmich }) => (
          <tr key={gallery}>
            <td>
              <code>{gallery}</code>
              {prerelease ? (
                ' (pre-release)'
              ) : (
                <>
                  , also as <code>{gallery.split('.', 1)[0]}</code>
                </>
              )}
            </td>
            <td>Immich {newestImmich} or older</td>
            <td>Immich {base}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
