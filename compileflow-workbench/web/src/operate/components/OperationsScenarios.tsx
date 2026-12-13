import {
  ArrowRightOutlined,
  BranchesOutlined,
  FieldTimeOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import {
  buildDeploymentDetailPath,
  createDurableRunPath,
  createOperateExecutionPath,
} from '@/shared/navigation/routes'

import styles from './OperationsScenarios.module.css'

const scenarios = [
  { key: 'canary', icon: BranchesOutlined, to: buildDeploymentDetailPath('deploy-002') },
  {
    key: 'agent',
    icon: FieldTimeOutlined,
    to: createDurableRunPath({ runId: '10000000-0000-4000-8000-000000000001' }),
  },
  {
    key: 'timeout',
    icon: ThunderboltOutlined,
    to: createOperateExecutionPath({ processCode: 'order-approval-bpmn', version: '1.2.0' }),
  },
] as const

export default function OperationsScenarios() {
  const { t } = useTranslation()
  return (
    <section className={styles.scenarios}>
      <h2>{t('standalone.scenarios')}</h2>
      {scenarios.map(({ key, icon: Icon, to }) => (
        <Link key={key} to={to} className={styles.scenario} data-kind={key}>
          <span className={styles.icon}>
            <Icon />
          </span>
          <div>
            <strong>{t(`standalone.${key}`)}</strong>
            <p>{t(`standalone.${key}Hint`)}</p>
          </div>
          <ArrowRightOutlined aria-hidden="true" />
        </Link>
      ))}
    </section>
  )
}
