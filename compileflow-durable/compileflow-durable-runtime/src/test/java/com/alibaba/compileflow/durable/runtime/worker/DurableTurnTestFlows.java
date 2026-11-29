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
package com.alibaba.compileflow.durable.runtime.worker;

final class DurableTurnTestFlows {
    private DurableTurnTestFlows() {
    }

    static String capacityCallFlow(String code, String childCode, int width, boolean waits) {
        StringBuilder xml = new StringBuilder(
                "<bpm code=\"" + code + "\"><start id=\"start\"><transition to=\"fork\"/></start><parallel id=\"fork\">");
        for (int index = 0; index < width; index++) {
            xml.append("<transition to=\"").append(waits ? "approval" : "call").append(index).append("\"/>");
        }
        xml.append("</parallel>");
        for (int index = 0; index < width; index++) {
            if (waits) {
                xml
                    .append("<waitTask id=\"approval")
                    .append(index)
                    .append("\"><transition to=\"call")
                    .append(index)
                    .append("\"/></waitTask>");
            }
            xml
                .append("<bpmCall id=\"call")
                .append(index)
                .append("\" code=\"")
                .append(childCode)
                .append("\" version=\"v1\"><transition to=\"join\"/></bpmCall>");
        }
        return xml
            .append("<parallel id=\"join\"><transition to=\"end\"/></parallel><end id=\"end\"/></bpm>")
            .toString();
    }

    static String terminalPublicationFlow(boolean fail) {
        String terminal = fail
                ? """
              <while id="finish" condition="counter > 0" maxIterations="1">
                <transition to="end"/>
                <start id="loopStart"><transition to="loopEnd"/></start>
                <end id="loopEnd"/>
              </while>
              <end id="end"/>
            """
                : "<end id=\"finish\"/>";
        return """
            <bpm code="turn.publication">
              <var name="counter" dataType="java.lang.Integer" inOutType="inner" defaultValue="0"/>
              <start id="start"><transition to="beforeFinal"/></start>
              <waitTask id="beforeFinal"><transition to="increment"/></waitTask>
              <autoTask id="increment">
                <action type="class" execution="replayable" class="%s" method="increment">
                  <input source="counter" target="value" dataType="int"/>
                  <output dataType="int" target="counter"/>
                </action>
                <transition to="finish"/>
              </autoTask>
              %s
            </bpm>
            """
            .formatted(DurableTurnWorkerTest.WorkerActions.class.getName(), terminal);
    }

    static String completedFlow(String code) {
        return """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="100,0,32,32"/>
            </bpm>
            """
            .formatted(code);
    }

    static String waitFlow() {
        return """
            <bpm code="turn.wait">
              <start id="start" g="0,0,32,32"><transition to="approval"/></start>
              <waitTask id="approval" event="approved" g="60,0,100,40">
                <transition to="end"/>
              </waitTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """;
    }

    static String timerFlow() {
        return """
            <bpm code="turn.timer">
              <start id="start" g="0,0,32,32"><transition to="cooling"/></start>
              <timerTask id="cooling" duration="PT5M" g="60,0,100,40">
                <transition to="end"/>
              </timerTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """;
    }

    static String effectFlow() {
        return """
            <bpm code="turn.effect">
              <start id="start" g="0,0,32,32"><transition to="externalCall"/></start>
              <autoTask id="externalCall" g="60,0,100,40">
                <action type="class" execution="effect" class="%s" method="mustNotRun"/>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """
            .formatted(DurableTurnWorkerTest.WorkerActions.class.getName());
    }

    static String childFlow() {
        return """
            <bpm code="turn.child">
              <start id="start" g="0,0,32,32"><transition to="call"/></start>
              <bpmCall id="call" code="child.flow" version="v1" g="60,0,100,40">
                <transition to="end"/>
              </bpmCall>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """;
    }

    static String childWaitFlow() {
        return """
            <bpm code="child.flow">
              <start id="start" g="0,0,32,32"><transition to="approval"/></start>
              <waitTask id="approval" event="approved" g="60,0,100,40">
                <transition to="end"/>
              </waitTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """;
    }
}
