use quiche::h3::NameValue;
use std::collections::HashMap;
use std::collections::HashSet;
use std::error::Error;
use std::io;
use std::net::UdpSocket;
use std::process;
use std::time::Duration;
use std::time::Instant;
use std::time::SystemTime;
use std::time::UNIX_EPOCH;

const BUFFER_SIZE: usize = 65_535;
const REQUEST_COUNT: u64 = 65;
const DATAGRAM_STREAMS: [u64; 2] = [0, 256];
const RESET_STREAM: u64 = 4;

fn main() -> Result<(), Box<dyn Error>> {
    let address = std::env::args().nth(1).ok_or_else(|| other("missing server address"))?;
    let remote = address.parse()?;
    let socket = UdpSocket::bind("127.0.0.1:0")?;
    socket.set_nonblocking(true)?;

    let mut config = quiche::Config::new(quiche::PROTOCOL_VERSION)?;
    config.verify_peer(false);
    config.set_application_protos(&[b"h3"])?;
    config.set_max_idle_timeout(10_000);
    config.set_initial_max_data(10_000_000);
    config.set_initial_max_stream_data_bidi_local(1_000_000);
    config.set_initial_max_stream_data_bidi_remote(1_000_000);
    config.set_initial_max_stream_data_uni(1_000_000);
    config.set_initial_max_streams_bidi(128);
    config.set_initial_max_streams_uni(16);
    config.set_max_recv_udp_payload_size(BUFFER_SIZE);
    config.set_max_send_udp_payload_size(1452);
    config.enable_dgram(true, 16, 16);
    config.enable_pacing(false);

    let nanos = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos();
    let scid = ((nanos as u64) ^ ((process::id() as u64) << 32)).to_be_bytes();
    let scid = quiche::ConnectionId::from_ref(&scid);
    let local = socket.local_addr()?;
    let mut connection = quiche::connect(Some("localhost"), &scid, local, remote, &mut config)?;
    let mut h3 = None;
    let mut input = [0; BUFFER_SIZE];
    let mut output = [0; BUFFER_SIZE];
    let mut requests_sent = false;
    let mut datagrams_sent = false;
    let mut request_fin_sent = false;
    let mut close_sent = false;
    let mut responses = HashSet::new();
    let mut finished = HashSet::new();
    let mut replies: HashMap<u64, Vec<String>> = HashMap::new();
    let started = Instant::now();

    while started.elapsed() < Duration::from_secs(20) {
        if connection.timeout().is_some_and(|v| v.is_zero()) {
            connection.on_timeout();
        }
        loop {
            let (length, from) = match socket.recv_from(&mut input) {
                Ok(v) => v,
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => break,
                Err(e) => return Err(e.into()),
            };
            let info = quiche::RecvInfo { to: local, from };
            connection.recv(&mut input[..length], info)?;
        }

        if connection.is_established() && h3.is_none() {
            let mut config = quiche::h3::Config::new()?;
            config.enable_extended_connect(true);
            h3 = Some(quiche::h3::Connection::with_transport(&mut connection, &config)?);
        }

        if let Some(session) = h3.as_mut() {
            if !requests_sent {
                for index in 0..REQUEST_COUNT {
                    let stream_id = index * 4;
                    let datagram = DATAGRAM_STREAMS.contains(&stream_id);
                    let headers = vec![
                        quiche::h3::Header::new(b":method", b"CONNECT"),
                        quiche::h3::Header::new(b":protocol", b"connect-udp"),
                        quiche::h3::Header::new(b":scheme", b"https"),
                        quiche::h3::Header::new(b":authority", b"localhost"),
                        quiche::h3::Header::new(b":path", b"/udp"),
                        quiche::h3::Header::new(b"x-rust-client", b"interop"),
                    ];
                    let sent = session.send_request(&mut connection, &headers, !datagram && stream_id != RESET_STREAM)?;
                    assert_eq!(stream_id, sent);
                }
                session.send_body(&mut connection, RESET_STREAM, b"interrupted", false)?;
                let mut partial = Vec::new();
                put_varint(0, &mut partial)?;
                put_varint(65_536, &mut partial)?;
                partial.resize(partial.len() + 32_768, 0x5a);
                connection.stream_send(RESET_STREAM, &partial, false)?;
                requests_sent = true;
            }

            loop {
                match session.poll(&mut connection) {
                    Ok((stream_id, quiche::h3::Event::Headers { list, .. })) => {
                        assert_eq!(b"200".as_slice(), list.iter()
                            .find(|h| h.name() == b":status").map(|h| h.value()).unwrap_or_default());
                        assert!(responses.insert(stream_id));
                    },
                    Ok((stream_id, quiche::h3::Event::Data)) => {
                        loop {
                            match session.recv_body(&mut connection, stream_id, &mut input) {
                                Ok(0) => break,
                                Ok(_) => return Err(other("unexpected HTTP response body").into()),
                                Err(quiche::h3::Error::Done) => break,
                                Err(e) => return Err(e.into()),
                            }
                        }
                    },
                    Ok((stream_id, quiche::h3::Event::Finished)) => {
                        assert!(finished.insert(stream_id));
                    },
                    Ok((stream_id, quiche::h3::Event::Reset(error))) => {
                        return Err(other(format!("stream {stream_id} reset with {error}")).into());
                    },
                    Ok((_, quiche::h3::Event::GoAway)) |
                    Ok((_, quiche::h3::Event::PriorityUpdate)) => (),
                    Err(quiche::h3::Error::Done) => break,
                    Err(e) => return Err(e.into()),
                }
            }

            if !datagrams_sent && session.dgram_enabled_by_peer(&connection) {
                for stream_id in DATAGRAM_STREAMS {
                    for index in 0..3 {
                        let payload = format!("request-{stream_id}-{index}");
                        let mut frame = Vec::new();
                        put_varint(stream_id / 4, &mut frame)?;
                        frame.extend_from_slice(payload.as_bytes());
                        connection.dgram_send(&frame)?;
                    }
                }
                datagrams_sent = true;
            }

            let complete_replies = DATAGRAM_STREAMS.iter().all(|id| {
                replies.get(id).is_some_and(|values| values.len() == 3)
            });
            if complete_replies && !request_fin_sent {
                for stream_id in DATAGRAM_STREAMS {
                    session.send_body(&mut connection, stream_id, b"", true)?;
                }
                request_fin_sent = true;
            }
            if complete_replies && request_fin_sent && finished.len() == REQUEST_COUNT as usize - 1 && !close_sent {
                for stream_id in DATAGRAM_STREAMS {
                    let values = replies.get(&stream_id).unwrap();
                    for (index, value) in values.iter().enumerate() {
                        assert_eq!(format!("reply-{stream_id}-{index}"), *value);
                    }
                }
                session.send_goaway(&mut connection, 0)?;
                flush_packets(&socket, &mut connection, &mut output)?;
                connection.close(true, 0x100, b"done")?;
                close_sent = true;
            }
        }

        loop {
            let length = match connection.dgram_recv(&mut input) {
                Ok(v) => v,
                Err(quiche::Error::Done) => break,
                Err(e) => return Err(e.into()),
            };
            let (quarter, used) = get_varint(&input[..length])?;
            let stream_id = quarter.checked_mul(4).ok_or_else(|| other("stream id overflow"))?;
            assert!(DATAGRAM_STREAMS.contains(&stream_id));
            let payload = String::from_utf8(input[used..length].to_vec())?;
            if stream_id == 0 && payload == "reset-now" {
                connection.stream_shutdown(RESET_STREAM, quiche::Shutdown::Write, 91)?;
                continue;
            }
            replies.entry(stream_id).or_default().push(payload);
        }

        flush_packets(&socket, &mut connection, &mut output)?;

        if close_sent && connection.is_closed() {
            assert_eq!(REQUEST_COUNT as usize, responses.len());
            assert_eq!(REQUEST_COUNT as usize - 1, finished.len());
            println!("completed {REQUEST_COUNT} Extended CONNECT-UDP requests and six bidirectional DATAGRAMs");
            return Ok(());
        }
        std::thread::sleep(Duration::from_millis(1));
    }
    Err(other(format!("interoperability timed out: established={}, responses={}, finished={}, replies={replies:?}",
        connection.is_established(), responses.len(), finished.len())).into())
}

fn flush_packets(socket: &UdpSocket, connection: &mut quiche::Connection,
                 output: &mut [u8]) -> Result<(), Box<dyn Error>> {
    loop {
        let (length, send_info) = match connection.send(output) {
            Ok(v) => v,
            Err(quiche::Error::Done) => break,
            Err(e) => return Err(e.into()),
        };
        assert_eq!(length, socket.send_to(&output[..length], send_info.to)?);
    }
    Ok(())
}

fn put_varint(value: u64, output: &mut Vec<u8>) -> Result<(), Box<dyn Error>> {
    if value < 1 << 6 {
        output.push(value as u8);
    } else if value < 1 << 14 {
        output.extend_from_slice(&((value as u16) | 0x4000).to_be_bytes());
    } else if value < 1 << 30 {
        output.extend_from_slice(&((value as u32) | 0x8000_0000).to_be_bytes());
    } else if value < 1 << 62 {
        output.extend_from_slice(&(value | 0xc000_0000_0000_0000).to_be_bytes());
    } else {
        return Err(other("varint overflow").into());
    }
    Ok(())
}

fn get_varint(input: &[u8]) -> Result<(u64, usize), Box<dyn Error>> {
    let first = *input.first().ok_or_else(|| other("missing varint"))?;
    let length = 1usize << (first >> 6);
    if input.len() < length {
        return Err(other("truncated varint").into());
    }
    let mut value = (first & 0x3f) as u64;
    for byte in &input[1..length] {
        value = (value << 8) | *byte as u64;
    }
    Ok((value, length))
}

fn other(message: impl Into<String>) -> io::Error {
    io::Error::other(message.into())
}
