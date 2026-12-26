// Prints a Spotless -DspotlessFiles regex that matches exactly one file under backend/.
// Usage: node spotless-regex.js <path below backend/, forward slashes>
// Spotless matches against absolute paths with OS separators, so segments are joined
// with a class that accepts both / and \.
const rel = process.argv[2] || '';
const escape = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
const sep = '[\\\\/]';
process.stdout.write('.*' + sep + 'backend' + sep + rel.split('/').filter(Boolean).map(escape).join(sep));
