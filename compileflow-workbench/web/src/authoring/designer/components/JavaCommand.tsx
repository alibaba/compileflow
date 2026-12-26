import { Input } from 'antd'
import { useTranslation } from 'react-i18next'

import CodeBlock from '@/shared/components/CodeBlock'

export function JavaCommand({ command, label }: { command: string; label: string }) {
  const { t } = useTranslation()
  if (typeof navigator.clipboard?.writeText !== 'function') {
    return (
      <label>
        {t('standalone.designerJava.manualCopy')}
        <Input.TextArea
          aria-label={label}
          value={command}
          autoSize={{ minRows: 2, maxRows: 6 }}
          onFocus={(event) => event.currentTarget.select()}
          readOnly
          spellCheck={false}
        />
      </label>
    )
  }
  return (
    <CodeBlock
      key={command}
      code={command}
      language="bash"
      copyLabel={label}
      showLineNumbers={false}
      downloadable={false}
    />
  )
}
