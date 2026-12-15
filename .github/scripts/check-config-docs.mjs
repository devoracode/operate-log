import {readFileSync} from 'node:fs';
import {join, relative} from 'node:path';
import {fileURLToPath} from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const metadataPath = join(root, 'operate-log-spring-boot-starter/target/classes/META-INF/spring-configuration-metadata.json');
const readmePath = join(root, 'README.md');

function fail(message) {
    console.error(message);
    process.exit(1);
}

let metadata;
try {
    metadata = JSON.parse(readFileSync(metadataPath, 'utf8'));
} catch (error) {
    fail(`Cannot read ${relative(root, metadataPath)}. Run the Maven build before this check.`);
}

const properties = new Map();
for (const property of metadata.properties ?? []) {
    properties.set(property.name, property);
}
if (properties.size === 0) {
    fail(`${relative(root, metadataPath)} contains no configuration properties.`);
}

const readme = readFileSync(readmePath, 'utf8').replaceAll('\r\n', '\n');
const documented = new Map();
for (const line of readme.split('\n')) {
    if (!line.startsWith('| `operate-log.')) {
        continue;
    }
    const cells = line.split('|').map(cell => cell.trim());
    if (cells.length < 4) {
        continue;
    }
    const name = cells[1].replace(/^`|`$/g, '');
    if (!name.startsWith('operate-log.')) {
        continue;
    }
    if (documented.has(name)) {
        fail(`README documents ${name} more than once.`);
    }
    documented.set(name, cells[2].replace(/^`|`$/g, ''));
}

for (const name of properties.keys()) {
    if (!documented.has(name)) {
        fail(`README is missing configuration property ${name}.`);
    }
}
for (const name of documented.keys()) {
    if (!properties.has(name)) {
        fail(`README documents unknown configuration property ${name}.`);
    }
}

function expectedDefault(property) {
    if (property.defaultValue === undefined || property.defaultValue === null) {
        if (property.name === 'operate-log.mask.fields') {
            return '空';
        }
        if (property.name === 'operate-log.payload.ignore-types') {
            return '19 项内置';
        }
        return '';
    }
    if (property.defaultValue === '') {
        return '""';
    }
    return String(property.defaultValue);
}

for (const [name, property] of properties) {
    const expected = expectedDefault(property);
    const actual = documented.get(name);
    if (actual !== expected) {
        fail(`README default for ${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}.`);
    }
}

console.log(`Configuration docs match spring-configuration-metadata.json (${properties.size} properties).`);
