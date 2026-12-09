use aura_sdk::{
    negotiate_server_info, parse_sse_frame, AuraSnapshot, JarvisChatRequest, LinkClaimRequest,
    LinkClaimResponse, LinkInfoResponse, RemoteCommandRequest, SmartHubCommandRequest,
};

#[test]
fn test_frozen_auraamp_v1_golden_fixtures() {
    let f1: LinkInfoResponse = serde_json::from_str(include_str!(
        "../../../docs/fixtures/auraamp_v1/01_link_info_response.json"
    ))
    .expect("01_link_info_response");
    let cap = negotiate_server_info(&f1).expect("negotiate v1");
    assert_eq!(cap.protocol_version, 1);

    let f2: serde_json::Value = serde_json::from_str(include_str!(
        "../../../docs/fixtures/auraamp_v1/02_link_claim_request_response.json"
    ))
    .expect("02_link_claim");
    let _req: LinkClaimRequest = serde_json::from_value(f2["request"].clone()).expect("req");
    let _resp: LinkClaimResponse = serde_json::from_value(f2["response"].clone()).expect("resp");

    let f4: serde_json::Value = serde_json::from_str(include_str!(
        "../../../docs/fixtures/auraamp_v1/04_auraconnect_hello_and_sse.json"
    ))
    .expect("04_sse");
    for frame in f4["sse_frames"].as_array().unwrap() {
        let parsed = parse_sse_frame(frame.as_str().unwrap()).expect("sse parse");
        assert!(!parsed.event.is_empty());
    }

    let f5: serde_json::Value = serde_json::from_str(include_str!(
        "../../../docs/fixtures/auraamp_v1/05_remote_playback_and_queue.json"
    ))
    .expect("05_remote");
    let _rcmd: RemoteCommandRequest =
        serde_json::from_value(f5["remote_command"].clone()).expect("remote cmd");

    let f6: serde_json::Value = serde_json::from_str(include_str!(
        "../../../docs/fixtures/auraamp_v1/06_aurasync_snapshot_and_delta.json"
    ))
    .expect("06_sync");
    let _snap: AuraSnapshot = serde_json::from_value(f6["snapshot"].clone()).expect("snapshot");

    let f8: serde_json::Value = serde_json::from_str(include_str!(
        "../../../docs/fixtures/auraamp_v1/08_smarthub_and_jarvis_v1.json"
    ))
    .expect("08_smarthub_jarvis");
    let _sh: SmartHubCommandRequest =
        serde_json::from_value(f8["smarthub_command"].clone()).expect("smarthub cmd");
    let _jc: JarvisChatRequest =
        serde_json::from_value(f8["jarvis_chat_stream"].clone()).expect("jarvis chat");
}
