/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.compileflow.engine.tbbpm.parser;

import com.alibaba.compileflow.engine.core.xml.parser.ParseContext;
import com.alibaba.compileflow.engine.core.xml.parser.XmlSource;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModelConstants;
import com.alibaba.compileflow.engine.tbbpm.model.WaitTaskNode;

/**
 * XML parser for TBBPM wait task nodes.
 *
 * @author wuxiang
 * @author yusu
 */
class WaitTaskParser extends AbstractTbbpmElementParser<WaitTaskNode> {
    @Override
    protected WaitTaskNode doParse(XmlSource xmlSource, ParseContext parseContext) throws Exception {
        WaitTaskNode waitTaskNode = new WaitTaskNode();
        parseCommonNodeAttributes(xmlSource, waitTaskNode);
        waitTaskNode.setEvent(xmlSource.getString(TbbpmModelConstants.ATTRIBUTE_EVENT));
        waitTaskNode.setTimeout(xmlSource.getString(TbbpmModelConstants.ATTRIBUTE_TIMEOUT));
        waitTaskNode.setTimeoutExpression(xmlSource.getString(TbbpmModelConstants.ATTRIBUTE_TIMEOUT_EXPRESSION));
        waitTaskNode.setOutcomeVariable(xmlSource.getString("outcomeVariable"));
        waitTaskNode.setResolvedAtVariable(xmlSource.getString("resolvedAtVariable"));
        waitTaskNode.setDeadlineAt(xmlSource.getString("deadlineAt"));
        waitTaskNode.setDeadlineAtExpression(xmlSource.getString("deadlineAtExpression"));
        return waitTaskNode;
    }

    @Override
    public String getName() {
        return TbbpmModelConstants.WAIT_TASK;
    }
}
