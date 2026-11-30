"""Make a test-only wait sampler from the frozen renderlevel-causes probe, leaving it unchanged."""
import argparse
import shutil
from pathlib import Path


def replace_once(text, before, after):
    if text.count(before) != 1:
        raise ValueError(f'Unrecognized renderlevel-causes probe: expected exactly one {before!r}')
    return text.replace(before, after)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('input', type=Path, help='Evidence root containing existing tools/ and runtime-cache/')
    parser.add_argument('output', type=Path, help='A different, new evidence root under run/release-evidence')
    args = parser.parse_args()
    source, out = args.input.resolve(strict=True), args.output.resolve()
    if out.is_relative_to(source):
        parser.error('Output cannot be created under the old evidence')
    tools = source / 'tools'
    changes = {}

    cause = (tools / 'CauseMeter.java').read_text(encoding='utf8')
    cause = replace_once(cause, '    private static boolean idleDone;', '''    private static boolean idleDone;
    private static WinThreadStateTrace threadState;

    public static void beginState(int path) { threadState.begin(frame, path); }
    public static void endState() { threadState.end(); }
''')
    cause = replace_once(cause, '    static void write(int size) throws IOException {', '''    static void write(int size) throws IOException {
        try {
            threadState.finish(Path.of("."));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while saving the wait trace", error);
        }
''')
    marker = '        if(GL11C.glGetError()!=GL11C.GL_NO_ERROR) throw new IllegalStateException("GL error during idle calibration");'
    changes['CauseMeter.java'] = replace_once(cause, marker, marker + '''
        threadState = WinThreadStateTrace.start();
        threadState.calibrate();''')
    level = (tools / 'LevelScopeMixin.java').read_text(encoding='utf8')
    marker = '        try { original.call(buffer); }\n        finally {'
    level = replace_once(level, marker + '\n            long spent=',
                         '        CauseMeter.beginState(CauseMeter.SKY);\n' + marker
                         + '\n            CauseMeter.endState();\n            long spent=')
    level = replace_once(level, marker + ' CauseMeter.add(CauseMeter.CLOUD,System.nanoTime()-start,false); }',
        '''        CauseMeter.beginState(CauseMeter.CLOUD);
        try { original.call(buffer); }
        finally {
            CauseMeter.endState();
            CauseMeter.add(CauseMeter.CLOUD,System.nanoTime()-start,false);
        }''')
    changes['LevelScopeMixin.java'] = level
    mdi = (tools / 'MdiCauseMixin.java').read_text(encoding='utf8')
    changes['MdiCauseMixin.java'] = replace_once(mdi,
        '        try { original.call(vao); } finally { CauseMeter.add(CauseMeter.MDI,System.nanoTime()-t,false); }',
        '''        CauseMeter.beginState(CauseMeter.MDI);
        try { original.call(vao); } finally {
            CauseMeter.endState();
            CauseMeter.add(CauseMeter.MDI,System.nanoTime()-t,false);
        }''')
    upload = (tools / 'UploadGLMixin.java').read_text(encoding='utf8')
    changes['UploadGLMixin.java'] = replace_once(upload, '        try { original.call(vao); }\n        finally {',
        '''        CauseMeter.beginState(vao==0 ? CauseMeter.UP_ZERO : CauseMeter.UP_BIND);
        try { original.call(vao); }
        finally {
            CauseMeter.endState();''')
    arena = (tools / 'ArenaScopeMixin.java').read_text(encoding='utf8')
    changes['ArenaScopeMixin.java'] = replace_once(arena, '        int size=original.call(buffer,pname);', '''        int size;
        CauseMeter.beginState(CauseMeter.QUERY_FIRST);
        try { size=original.call(buffer,pname); } finally { CauseMeter.endState(); }''')
    runner = (tools / 'run.py').read_text(encoding='utf8')
    changes['run.py'] = replace_once(runner, "('scopes.csv', 'causes.csv', 'idle-calibration.csv')",
                                   "('scopes.csv', 'causes.csv', 'idle-calibration.csv', 'thread-state.csv',"
                                   " 'thread-state-calls.csv', 'thread-state.properties')")

    out.mkdir()
    shutil.copytree(tools, out / 'tools', ignore=shutil.ignore_patterns('__pycache__'))
    shutil.copytree(source / 'runtime-cache', out / 'runtime-cache')
    for name, content in changes.items():
        (out / 'tools' / name).write_text(content, encoding='utf8')
    shutil.copy(Path(__file__).with_name('WinThreadStateTrace.java'), out / 'tools')


if __name__ == '__main__':
    main()
